package com.walkingtogether.features.safety

import kotlinx.serialization.Serializable

@Serializable
data class ReportRequest(
    val targetType: String = "ROUTE",
    val targetId: Long,
    val reason: String,
    val comment: String? = null,
    /** Required for targetType=MESSAGE: the message is looked up inside this route. */
    val routeId: Long? = null,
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

@Serializable
data class ReportDto(
    val id: Long,
    val reporterId: Long,
    val targetType: String,
    val targetId: Long,
    val targetTitle: String? = null,
    val reason: String,
    val comment: String? = null,
    val status: String,
    val createdAt: String,
)

@Serializable
data class ReportListResponse(
    val items: List<ReportDto>,
    val total: Long,
    val limit: Int,
    val offset: Int,
)

@Serializable
data class UpdateReportRequest(
    val status: String,
    val hideTarget: Boolean = false,
)
