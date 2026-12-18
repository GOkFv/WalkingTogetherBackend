package com.walkingtogether.features.safety

import kotlinx.serialization.Serializable

@Serializable
data class ReportRequest(
    val targetType: String = "ROUTE",
    val targetId: Long,
    val reason: String,
    val comment: String? = null,
)

@Serializable
data class ReportCreatedResponse(val id: Long)

@Serializable
data class BlockedUserDto(val id: Long, val username: String)

@Serializable
data class BlockedUsersResponse(
    val userIds: List<Long>,
    val users: List<BlockedUserDto> = emptyList(),
)
