package com.walkingtogether.features.friends

import kotlinx.serialization.Serializable

@Serializable
data class AddFriendRequest(val code: String)

@Serializable
data class FriendDto(
    val id: Long,
    val username: String,
    val avatarUpdatedAt: String? = null,
    val unreadCount: Int = 0,
)

@Serializable
data class FriendRequestDto(
    val id: Long,
    val userId: Long,
    val username: String,
    val avatarUpdatedAt: String? = null,
    val createdAt: String,
)

@Serializable
data class FriendsOverviewResponse(
    val myCode: String,
    val friends: List<FriendDto> = emptyList(),
    val incoming: List<FriendRequestDto> = emptyList(),
    val outgoing: List<FriendRequestDto> = emptyList(),
    val totalFriends: Int = friends.size,
)

/** One global user-search hit. Only the public display name and relation are exposed. */
@Serializable
data class UserSearchResultDto(
    val id: Long,
    val username: String,
    /** NONE, FRIEND, OUTGOING or INCOMING. */
    val relation: String = "NONE",
    /** Pending friend-request id, so the client can accept/cancel it. */
    val requestId: Long? = null,
)

@Serializable
data class UserSearchResponse(
    val query: String,
    val results: List<UserSearchResultDto> = emptyList(),
)

/** Normalizes a search query so blank/too-short input never hits the database. */
object UserSearchQuery {
    const val MIN_LENGTH = 2
    const val MAX_LENGTH = 50
    const val LIMIT = 20

    fun normalize(raw: String): String =
        raw.trim().replace(Regex("\\s+"), " ").take(MAX_LENGTH)

    fun isSearchable(normalized: String): Boolean = normalized.length >= MIN_LENGTH
}

/**
 * Maps the viewer's relationship to another user. Kept pure so it is unit-tested
 * without a database; a self hit can never be produced by repository.searchUsers.
 */
fun userSearchRelation(viewerId: Long, record: FriendshipRecord?): Pair<String, Long?> {
    if (record == null) return "NONE" to null
    return when {
        record.status == "ACCEPTED" -> "FRIEND" to null
        record.requesterId == viewerId -> "OUTGOING" to record.id
        else -> "INCOMING" to record.id
    }
}

/** Public profile of an accepted friend (never email or exact birth date). */
@Serializable
data class PublicProfileResponse(
    val id: Long,
    val username: String,
    val bio: String? = null,
    val gender: String? = null,
    val age: Int? = null,
    val zodiac: String? = null,
    val interests: List<String> = emptyList(),
    val avatarUpdatedAt: String? = null,
    val status: String = "HIDDEN",
    val isFriend: Boolean = false,
    val isFollowing: Boolean = false,
    val followersCount: Int? = null,
    val followingCount: Int? = null,
)
