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
