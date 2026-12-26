package com.walkingtogether.features.safety

import com.walkingtogether.features.auth.table.Users
import com.walkingtogether.features.friends.FriendshipsTable
import org.jetbrains.exposed.dao.id.LongIdTable
import org.jetbrains.exposed.dao.id.EntityID
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.Table
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.or
import org.jetbrains.exposed.sql.deleteWhere
import org.jetbrains.exposed.sql.insertAndGetId
import org.jetbrains.exposed.sql.insertIgnore
import org.jetbrains.exposed.sql.javatime.timestampWithTimeZone
import org.jetbrains.exposed.sql.SortOrder
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.transactions.transaction
import org.jetbrains.exposed.sql.update
import java.time.OffsetDateTime

object UserBlocksTable : Table("user_blocks") {
    val blockerId = long("blocker_id")
    val blockedId = long("blocked_id")
    val createdAt = timestampWithTimeZone("created_at")
    override val primaryKey = PrimaryKey(blockerId, blockedId)
}

object ContentReportsTable : LongIdTable("content_reports") {
    val reporterId = long("reporter_id")
    val targetType = varchar("target_type", 16)
    val targetId = long("target_id")
    val reason = varchar("reason", 32)
    val comment = varchar("comment", 500).nullable()
    val status = varchar("status", 16).default("OPEN")
    val createdAt = timestampWithTimeZone("created_at")
}

interface SafetyRepository {
    suspend fun block(blockerId: Long, blockedId: Long)

    suspend fun unblock(blockerId: Long, blockedId: Long)

    suspend fun blockedUserIds(userId: Long): List<Long>

    suspend fun blockedUsers(userId: Long): List<BlockedUserDto>

    suspend fun report(
        reporterId: Long,
        targetType: String,
        targetId: Long,
        reason: String,
        comment: String?,
    ): Long

    suspend fun listReports(status: String?, limit: Int, offset: Int): List<ReportRecord>

    suspend fun countReports(status: String?): Long

    suspend fun findReport(id: Long): ReportRecord?

    suspend fun updateReportStatus(id: Long, status: String): Boolean

    suspend fun findOpenReportByReporter(reporterId: Long, targetType: String, targetId: Long): ReportRecord?

    suspend fun countDistinctOpenReportersSince(
        targetType: String,
        targetId: Long,
        since: OffsetDateTime,
    ): Int
}

data class ReportRecord(
    val id: Long,
    val reporterId: Long,
    val targetType: String,
    val targetId: Long,
    val reason: String,
    val comment: String?,
    val status: String,
    val createdAt: OffsetDateTime,
)

class ExposedSafetyRepository : SafetyRepository {

    override suspend fun block(blockerId: Long, blockedId: Long) {
        transaction {
            UserBlocksTable.insertIgnore {
                it[UserBlocksTable.blockerId] = blockerId
                it[UserBlocksTable.blockedId] = blockedId
            }
            // A block ends any friendship and pending requests in both directions.
            FriendshipsTable.deleteWhere {
                ((FriendshipsTable.requesterId eq EntityID(blockerId, Users)) and
                    (FriendshipsTable.addresseeId eq EntityID(blockedId, Users))) or
                    ((FriendshipsTable.requesterId eq EntityID(blockedId, Users)) and
                        (FriendshipsTable.addresseeId eq EntityID(blockerId, Users)))
            }
        }
    }

    override suspend fun unblock(blockerId: Long, blockedId: Long) {
        transaction {
            UserBlocksTable.deleteWhere {
                (UserBlocksTable.blockerId eq blockerId) and (UserBlocksTable.blockedId eq blockedId)
            }
        }
    }

    override suspend fun blockedUserIds(userId: Long): List<Long> = transaction {
        UserBlocksTable.selectAll()
            .where { UserBlocksTable.blockerId eq userId }
            .map { it[UserBlocksTable.blockedId] }
    }

    override suspend fun blockedUsers(userId: Long): List<BlockedUserDto> = transaction {
        val ids = UserBlocksTable.select(UserBlocksTable.blockedId)
            .where { UserBlocksTable.blockerId eq userId }
            .orderBy(UserBlocksTable.blockedId)
            .map { it[UserBlocksTable.blockedId] }
        if (ids.isEmpty()) return@transaction emptyList()
        val names = Users.select(Users.id, Users.username)
            .where { Users.id inList ids.map { EntityID(it, Users) } }
            .associate { it[Users.id].value to it[Users.username] }
        ids.map { BlockedUserDto(it, names[it] ?: "Пользователь #$it") }
    }

    override suspend fun report(
        reporterId: Long,
        targetType: String,
        targetId: Long,
        reason: String,
        comment: String?,
    ): Long = transaction {
        ContentReportsTable.insertAndGetId {
            it[ContentReportsTable.reporterId] = reporterId
            it[ContentReportsTable.targetType] = targetType
            it[ContentReportsTable.targetId] = targetId
            it[ContentReportsTable.reason] = reason
            it[ContentReportsTable.comment] = comment
        }.value
    }

    override suspend fun listReports(status: String?, limit: Int, offset: Int): List<ReportRecord> =
        transaction {
            var query = ContentReportsTable.selectAll()
            if (status != null) query = query.where { ContentReportsTable.status eq status }
            query.orderBy(ContentReportsTable.createdAt to SortOrder.DESC, ContentReportsTable.id to SortOrder.DESC)
                .limit(limit, offset.toLong())
                .map { it.toReportRecord() }
        }

    override suspend fun countReports(status: String?): Long = transaction {
        var query = ContentReportsTable.selectAll()
        if (status != null) query = query.where { ContentReportsTable.status eq status }
        query.count()
    }

    override suspend fun findReport(id: Long): ReportRecord? = transaction {
        ContentReportsTable.selectAll()
            .where { ContentReportsTable.id eq EntityID(id, ContentReportsTable) }
            .limit(1)
            .singleOrNull()
            ?.toReportRecord()
    }

    override suspend fun updateReportStatus(id: Long, status: String): Boolean = transaction {
        ContentReportsTable.update({ ContentReportsTable.id eq EntityID(id, ContentReportsTable) }) {
            it[ContentReportsTable.status] = status
        } > 0
    }

    override suspend fun findOpenReportByReporter(
        reporterId: Long,
        targetType: String,
        targetId: Long,
    ): ReportRecord? = transaction {
        ContentReportsTable.selectAll()
            .where {
                (ContentReportsTable.reporterId eq reporterId) and
                    (ContentReportsTable.targetType eq targetType) and
                    (ContentReportsTable.targetId eq targetId) and
                    (ContentReportsTable.status eq "OPEN")
            }
            .orderBy(ContentReportsTable.id to SortOrder.DESC)
            .limit(1)
            .singleOrNull()
            ?.toReportRecord()
    }

    override suspend fun countDistinctOpenReportersSince(
        targetType: String,
        targetId: Long,
        since: OffsetDateTime,
    ): Int = transaction {
        ContentReportsTable.select(ContentReportsTable.reporterId, ContentReportsTable.createdAt)
            .where {
                (ContentReportsTable.targetType eq targetType) and
                    (ContentReportsTable.targetId eq targetId) and
                    (ContentReportsTable.status eq "OPEN")
            }
            .mapNotNull { row ->
                row[ContentReportsTable.createdAt]
                    .takeIf { !it.isBefore(since) }
                    ?.let { row[ContentReportsTable.reporterId] }
            }
            .distinct()
            .size
    }

    private fun org.jetbrains.exposed.sql.ResultRow.toReportRecord(): ReportRecord =
        ReportRecord(
            id = this[ContentReportsTable.id].value,
            reporterId = this[ContentReportsTable.reporterId],
            targetType = this[ContentReportsTable.targetType],
            targetId = this[ContentReportsTable.targetId],
            reason = this[ContentReportsTable.reason],
            comment = this[ContentReportsTable.comment],
            status = this[ContentReportsTable.status],
            createdAt = this[ContentReportsTable.createdAt],
        )
}
