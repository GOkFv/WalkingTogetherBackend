package com.walkingtogether.features.friends

import java.time.OffsetDateTime

/**
 * In-memory [FriendRepository] for tests that only need the friendship graph
 * (direct-message photos, direct-message send, invite-friends). Requests are
 * kept in memory so [FriendService] can also run without a database.
 */
class InMemoryFriendRepository(
    friendPairs: Set<Pair<Long, Long>> = emptySet(),
    usernames: Map<Long, String> = emptyMap(),
) : FriendRepository {

    private val usernames = usernames.toMutableMap()
    private val friends = mutableSetOf<Pair<Long, Long>>().apply {
        friendPairs.forEach { (a, b) -> add(pair(a, b)) }
    }
    private val requests = mutableListOf<FriendshipRecord>()
    private var nextRequestId = 1L
    private var nextMessageId = 1L

    fun addFriends(a: Long, b: Long) {
        friends += pair(a, b)
    }

    fun removeFriends(a: Long, b: Long) {
        friends -= pair(a, b)
    }

    override suspend fun friendCode(userId: Long): String? = "CODE$userId"

    override suspend fun findUserIdByFriendCode(code: String): Long? = null

    override suspend fun findRelationship(a: Long, b: Long): FriendshipRecord? =
        findRequestBetween(a, b)

    override suspend fun findRequestById(requestId: Long): FriendshipRecord? =
        requests.firstOrNull { it.id == requestId }

    override suspend fun createRequest(
        requesterId: Long,
        addresseeId: Long,
        now: OffsetDateTime,
    ): Long {
        val id = nextRequestId++
        requests += FriendshipRecord(id, requesterId, addresseeId, "PENDING", now)
        return id
    }

    override suspend fun acceptRequest(requestId: Long, addresseeId: Long, now: OffsetDateTime): Boolean {
        val index = requests.indexOfFirst {
            it.id == requestId && it.addresseeId == addresseeId && it.status == "PENDING"
        }
        if (index < 0) return false
        val pending = requests[index]
        requests[index] = pending.copy(status = "ACCEPTED")
        friends += pair(pending.requesterId, pending.addresseeId)
        return true
    }

    override suspend fun declineRequest(requestId: Long, addresseeId: Long): Boolean {
        val index = requests.indexOfFirst {
            it.id == requestId && it.addresseeId == addresseeId && it.status == "PENDING"
        }
        if (index < 0) return false
        requests.removeAt(index)
        return true
    }

    override suspend fun removeFriend(a: Long, b: Long): Boolean {
        val removed = friends.remove(pair(a, b))
        requests.removeAll { pair(it.requesterId, it.addresseeId) == pair(a, b) }
        return removed
    }

    override suspend fun deleteBetween(a: Long, b: Long): Boolean {
        val hadFriend = friends.remove(pair(a, b))
        val hadRequest = requests.removeAll { pair(it.requesterId, it.addresseeId) == pair(a, b) }
        return hadFriend || hadRequest
    }

    override suspend fun overview(userId: Long): FriendsOverviewResponse {
        val friendIds = friends
            .filter { it.first == userId || it.second == userId }
            .map { if (it.first == userId) it.second else it.first }
        val incoming = requests
            .filter { it.addresseeId == userId && it.status == "PENDING" }
            .map { request ->
                FriendRequestDto(
                    id = request.id,
                    userId = request.requesterId,
                    username = usernameOf(request.requesterId),
                    createdAt = request.createdAt.toString(),
                )
            }
        val outgoing = requests
            .filter { it.requesterId == userId && it.status == "PENDING" }
            .map { request ->
                FriendRequestDto(
                    id = request.id,
                    userId = request.addresseeId,
                    username = usernameOf(request.addresseeId),
                    createdAt = request.createdAt.toString(),
                )
            }
        return FriendsOverviewResponse(
            myCode = "CODE$userId",
            friends = friendIds.map { FriendDto(id = it, username = usernameOf(it)) },
            incoming = incoming,
            outgoing = outgoing,
            totalFriends = friendIds.size,
        )
    }

    private fun usernameOf(userId: Long): String = usernames[userId] ?: "user$userId"

    override suspend fun areFriends(a: Long, b: Long): Boolean = pair(a, b) in friends

    override suspend fun hasRelationship(a: Long, b: Long): Boolean =
        areFriends(a, b) || findRequestBetween(a, b) != null

    override suspend fun isBlockedBetween(a: Long, b: Long): Boolean = false

    override suspend fun userExists(userId: Long): Boolean = true

    override suspend fun searchUsers(
        viewerId: Long,
        query: String,
        limit: Int,
    ): List<UserSearchResultDto> = emptyList()

    private fun findRequestBetween(a: Long, b: Long): FriendshipRecord? =
        requests.firstOrNull { pair(it.requesterId, it.addresseeId) == pair(a, b) }

    private fun pair(a: Long, b: Long): Pair<Long, Long> =
        if (a <= b) a to b else b to a
}
