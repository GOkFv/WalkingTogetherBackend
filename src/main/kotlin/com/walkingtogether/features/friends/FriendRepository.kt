package com.walkingtogether.features.friends

import com.walkingtogether.features.auth.table.Users
import com.walkingtogether.features.messages.DirectMessagesTable
import com.walkingtogether.features.profile.UserAvatarsTable
import com.walkingtogether.features.safety.UserBlocksTable
import org.jetbrains.exposed.dao.id.EntityID
import org.jetbrains.exposed.dao.id.LongIdTable
import org.jetbrains.exposed.sql.ReferenceOption
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.SqlExpressionBuilder.like
import org.jetbrains.exposed.sql.SqlExpressionBuilder.neq
import org.jetbrains.exposed.sql.SortOrder
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.deleteWhere
import org.jetbrains.exposed.sql.insertAndGetId
import org.jetbrains.exposed.sql.SqlExpressionBuilder.isNull
import org.jetbrains.exposed.sql.lowerCase
import org.jetbrains.exposed.sql.or
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.transactions.transaction
import org.jetbrains.exposed.sql.update
import org.jetbrains.exposed.sql.javatime.timestampWithTimeZone
import java.time.OffsetDateTime

object FriendshipsTable : LongIdTable("friendships", "id") {
    val requesterId = reference("requester_id", Users, onDelete = ReferenceOption.CASCADE)
    val addresseeId = reference("addressee_id", Users, onDelete = ReferenceOption.CASCADE)
    val status = varchar("status", 16)
    val createdAt = timestampWithTimeZone("created_at")
    val respondedAt = timestampWithTimeZone("responded_at").nullable()
}

data class FriendshipRecord(
    val id: Long,
    val requesterId: Long,
    val addresseeId: Long,
    val status: String,
    val createdAt: OffsetDateTime,
)

interface FriendRepository {
    suspend fun friendCode(userId: Long): String?
    suspend fun findUserIdByFriendCode(code: String): Long?
    suspend fun findRelationship(a: Long, b: Long): FriendshipRecord?
    suspend fun findRequestById(requestId: Long): FriendshipRecord?
    suspend fun createRequest(requesterId: Long, addresseeId: Long, now: OffsetDateTime): Long
    suspend fun acceptRequest(requestId: Long, addresseeId: Long, now: OffsetDateTime): Boolean
    suspend fun declineRequest(requestId: Long, addresseeId: Long): Boolean
    suspend fun removeFriend(a: Long, b: Long): Boolean
    suspend fun deleteBetween(a: Long, b: Long): Boolean
    suspend fun overview(userId: Long): FriendsOverviewResponse
    suspend fun areFriends(a: Long, b: Long): Boolean
    suspend fun hasRelationship(a: Long, b: Long): Boolean
    suspend fun isBlockedBetween(a: Long, b: Long): Boolean
    suspend fun userExists(userId: Long): Boolean
    suspend fun searchUsers(viewerId: Long, query: String, limit: Int): List<UserSearchResultDto>
}

class ExposedFriendRepository : FriendRepository {

    override suspend fun friendCode(userId: Long): String? = transaction {
        Users.select(Users.friendCode)
            .where { Users.id eq userId }
            .limit(1)
            .singleOrNull()
            ?.get(Users.friendCode)
    }

    override suspend fun findUserIdByFriendCode(code: String): Long? = transaction {
        Users.select(Users.id)
            .where { Users.friendCode eq code }
            .limit(1)
            .singleOrNull()
            ?.get(Users.id)
            ?.value
    }

    override suspend fun findRelationship(a: Long, b: Long): FriendshipRecord? = transaction {
        FriendshipsTable.selectAll()
            .where { friendshipPairFilter(a, b) }
            .limit(1)
            .singleOrNull()
            ?.toRecord()
    }

    override suspend fun findRequestById(requestId: Long): FriendshipRecord? = transaction {
        FriendshipsTable.selectAll()
            .where { FriendshipsTable.id eq requestId }
            .limit(1)
            .singleOrNull()
            ?.toRecord()
    }

    override suspend fun createRequest(
        requesterId: Long,
        addresseeId: Long,
        now: OffsetDateTime,
    ): Long = transaction {
        FriendshipsTable.insertAndGetId {
            it[FriendshipsTable.requesterId] = EntityID(requesterId, Users)
            it[FriendshipsTable.addresseeId] = EntityID(addresseeId, Users)
            it[status] = "PENDING"
            it[createdAt] = now
        }.value
    }

    override suspend fun acceptRequest(
        requestId: Long,
        addresseeId: Long,
        now: OffsetDateTime,
    ): Boolean = transaction {
        FriendshipsTable.update({
            (FriendshipsTable.id eq requestId) and
                (FriendshipsTable.addresseeId eq EntityID(addresseeId, Users)) and
                (FriendshipsTable.status eq "PENDING")
        }) {
            it[status] = "ACCEPTED"
            it[respondedAt] = now
        } > 0
    }

    override suspend fun declineRequest(requestId: Long, addresseeId: Long): Boolean = transaction {
        FriendshipsTable.deleteWhere {
            (FriendshipsTable.id eq requestId) and
                (FriendshipsTable.addresseeId eq EntityID(addresseeId, Users)) and
                (FriendshipsTable.status eq "PENDING")
        } > 0
    }

    override suspend fun removeFriend(a: Long, b: Long): Boolean = transaction {
        FriendshipsTable.deleteWhere {
            friendshipPairFilter(a, b) and (FriendshipsTable.status eq "ACCEPTED")
        } > 0
    }

    override suspend fun deleteBetween(a: Long, b: Long): Boolean = transaction {
        FriendshipsTable.deleteWhere { friendshipPairFilter(a, b) } > 0
    }

    override suspend fun overview(userId: Long): FriendsOverviewResponse = transaction {
        val rows = FriendshipsTable.selectAll()
            .where {
                (FriendshipsTable.requesterId eq EntityID(userId, Users)) or
                    (FriendshipsTable.addresseeId eq EntityID(userId, Users))
            }
            .toList()
        val otherIds = rows.map { row ->
            if (row[FriendshipsTable.requesterId].value == userId) {
                row[FriendshipsTable.addresseeId].value
            } else {
                row[FriendshipsTable.requesterId].value
            }
        }.distinct()
        val names = if (otherIds.isEmpty()) emptyMap() else Users.select(Users.id, Users.username)
            .where { Users.id inList otherIds.map { EntityID(it, Users) } }
            .associate { it[Users.id].value to it[Users.username] }
        val avatars = if (otherIds.isEmpty()) emptyMap() else UserAvatarsTable
            .select(UserAvatarsTable.userId, UserAvatarsTable.updatedAt)
            .where { UserAvatarsTable.userId inList otherIds }
            .associate { it[UserAvatarsTable.userId] to it[UserAvatarsTable.updatedAt].toString() }
        val blocked = if (otherIds.isEmpty()) emptySet() else UserBlocksTable.selectAll()
            .where {
                (UserBlocksTable.blockerId eq userId) or (UserBlocksTable.blockedId eq userId)
            }
            .flatMap { row ->
                listOf(row[UserBlocksTable.blockerId], row[UserBlocksTable.blockedId])
            }
            .toSet()
        val unreadCounts = DirectMessagesTable.select(DirectMessagesTable.senderId)
            .where {
                (DirectMessagesTable.recipientId eq EntityID(userId, Users)) and
                    DirectMessagesTable.readAt.isNull()
            }
            .map { it[DirectMessagesTable.senderId].value }
            .groupingBy { it }
            .eachCount()

        val friends = ArrayList<FriendDto>()
        val incoming = ArrayList<FriendRequestDto>()
        val outgoing = ArrayList<FriendRequestDto>()
        for (row in rows) {
            val otherId = if (row[FriendshipsTable.requesterId].value == userId) {
                row[FriendshipsTable.addresseeId].value
            } else {
                row[FriendshipsTable.requesterId].value
            }
            if (otherId in blocked) continue
            val name = names[otherId] ?: "Пользователь #$otherId"
            val avatar = avatars[otherId]
            if (row[FriendshipsTable.status] == "ACCEPTED") {
                friends += FriendDto(
                    id = otherId,
                    username = name,
                    avatarUpdatedAt = avatar,
                    unreadCount = unreadCounts[otherId] ?: 0,
                )
            } else if (row[FriendshipsTable.addresseeId].value == userId) {
                incoming += FriendRequestDto(
                    id = row[FriendshipsTable.id].value,
                    userId = otherId,
                    username = name,
                    avatarUpdatedAt = avatar,
                    createdAt = row[FriendshipsTable.createdAt].toString(),
                )
            } else {
                outgoing += FriendRequestDto(
                    id = row[FriendshipsTable.id].value,
                    userId = otherId,
                    username = name,
                    avatarUpdatedAt = avatar,
                    createdAt = row[FriendshipsTable.createdAt].toString(),
                )
            }
        }
        friends.sortBy { it.username.lowercase() }
        incoming.sortByDescending { it.createdAt }
        outgoing.sortByDescending { it.createdAt }
        FriendsOverviewResponse(
            myCode = Users.select(Users.friendCode)
                .where { Users.id eq userId }
                .limit(1)
                .singleOrNull()
                ?.get(Users.friendCode)
                .orEmpty(),
            friends = friends,
            incoming = incoming,
            outgoing = outgoing,
            totalFriends = friends.size,
        )
    }

    override suspend fun areFriends(a: Long, b: Long): Boolean = transaction {
        FriendshipsTable.selectAll()
            .where { friendshipPairFilter(a, b) and (FriendshipsTable.status eq "ACCEPTED") }
            .limit(1)
            .any()
    }

    override suspend fun hasRelationship(a: Long, b: Long): Boolean = transaction {
        FriendshipsTable.selectAll().where { friendshipPairFilter(a, b) }.limit(1).any()
    }

    override suspend fun isBlockedBetween(a: Long, b: Long): Boolean = transaction {
        UserBlocksTable.selectAll()
            .where {
                ((UserBlocksTable.blockerId eq a) and (UserBlocksTable.blockedId eq b)) or
                    ((UserBlocksTable.blockerId eq b) and (UserBlocksTable.blockedId eq a))
            }
            .limit(1)
            .any()
    }

    override suspend fun userExists(userId: Long): Boolean = transaction {
        Users.select(Users.id).where { Users.id eq userId }.limit(1).any()
    }

    override suspend fun searchUsers(
        viewerId: Long,
        query: String,
        limit: Int,
    ): List<UserSearchResultDto> = transaction {
        val pattern = "%${escapeLike(query.lowercase())}%"
        val candidates = Users.select(Users.id, Users.username)
            .where {
                (Users.id neq EntityID(viewerId, Users)) and
                    (Users.username.lowerCase() like pattern)
            }
            .orderBy(Users.username to SortOrder.ASC)
            .limit(limit * 3)
            .toList()
        if (candidates.isEmpty()) return@transaction emptyList()

        val blocked = UserBlocksTable.selectAll()
            .where {
                (UserBlocksTable.blockerId eq viewerId) or (UserBlocksTable.blockedId eq viewerId)
            }
            .flatMap { row ->
                listOf(row[UserBlocksTable.blockerId], row[UserBlocksTable.blockedId])
            }
            .toSet()
        val relationships = FriendshipsTable.selectAll()
            .where {
                (FriendshipsTable.requesterId eq EntityID(viewerId, Users)) or
                    (FriendshipsTable.addresseeId eq EntityID(viewerId, Users))
            }
            .associate { row ->
                val otherId = if (row[FriendshipsTable.requesterId].value == viewerId) {
                    row[FriendshipsTable.addresseeId].value
                } else {
                    row[FriendshipsTable.requesterId].value
                }
                otherId to row.toRecord()
            }

        val startsWith = query.lowercase()
        candidates
            .mapNotNull { row ->
                val userId = row[Users.id].value
                if (userId in blocked) return@mapNotNull null
                val username = row[Users.username]
                val (relation, requestId) = userSearchRelation(viewerId, relationships[userId])
                UserSearchResultDto(
                    id = userId,
                    username = username,
                    relation = relation,
                    requestId = requestId,
                )
            }
            .sortedWith(
                compareBy<UserSearchResultDto>(
                    { !it.username.lowercase().startsWith(startsWith) },
                    { it.username.lowercase() },
                ),
            )
            .take(limit)
    }

    private fun org.jetbrains.exposed.sql.ResultRow.toRecord() = FriendshipRecord(
        id = this[FriendshipsTable.id].value,
        requesterId = this[FriendshipsTable.requesterId].value,
        addresseeId = this[FriendshipsTable.addresseeId].value,
        status = this[FriendshipsTable.status],
        createdAt = this[FriendshipsTable.createdAt],
    )
}

private fun friendshipPairFilter(a: Long, b: Long) =
    ((FriendshipsTable.requesterId eq EntityID(a, Users)) and
        (FriendshipsTable.addresseeId eq EntityID(b, Users))) or
        ((FriendshipsTable.requesterId eq EntityID(b, Users)) and
            (FriendshipsTable.addresseeId eq EntityID(a, Users)))

/** Escapes LIKE wildcards so a name with `%` or `_` is matched literally. */
private fun escapeLike(raw: String): String = buildString(raw.length) {
    for (ch in raw) {
        when (ch) {
            '\\' -> append("\\\\")
            '%' -> append("\\%")
            '_' -> append("\\_")
            else -> append(ch)
        }
    }
}
