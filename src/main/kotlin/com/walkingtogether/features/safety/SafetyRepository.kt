package com.walkingtogether.features.safety

import com.walkingtogether.features.auth.table.Users
import org.jetbrains.exposed.dao.id.LongIdTable
import org.jetbrains.exposed.dao.id.EntityID
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.Table
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.deleteWhere
import org.jetbrains.exposed.sql.insertAndGetId
import org.jetbrains.exposed.sql.insertIgnore
import org.jetbrains.exposed.sql.javatime.timestampWithTimeZone
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.transactions.transaction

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
}

class ExposedSafetyRepository : SafetyRepository {

    override suspend fun block(blockerId: Long, blockedId: Long) {
        transaction {
            UserBlocksTable.insertIgnore {
                it[UserBlocksTable.blockerId] = blockerId
                it[UserBlocksTable.blockedId] = blockedId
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
}
