package com.walkingtogether.features.safety

import com.walkingtogether.core.http.NotFoundException
import com.walkingtogether.core.http.ForbiddenException
import com.walkingtogether.core.http.ValidationException
import com.walkingtogether.features.auth.AuthRepository
import com.walkingtogether.features.auth.ExposedAuthRepository
import com.walkingtogether.features.routes.ExposedRouteRepository
import com.walkingtogether.features.routes.RouteRepository
import com.walkingtogether.features.chat.ChatRepository
import com.walkingtogether.features.chat.ExposedChatRepository
import com.walkingtogether.features.chat.ChatRouteAccess
import com.walkingtogether.features.profile.EmailSender
import com.walkingtogether.features.profile.defaultEmailSender
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.OffsetDateTime
import java.time.ZoneOffset

/** Жалобы на UGC и блокировки. Модерация самих жалоб — следующий этап (статус OPEN). */
class SafetyService(
    private val repository: SafetyRepository = ExposedSafetyRepository(),
    private val authRepository: AuthRepository = ExposedAuthRepository(),
    private val routeRepository: RouteRepository = ExposedRouteRepository(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val adminUserIds: Set<Long> = adminIdsFromEnv(),
    private val adminNotifyEmail: String? = System.getenv("ADMIN_NOTIFY_EMAIL")?.trim()?.takeIf { it.isNotEmpty() },
    private val emailSender: EmailSender? = defaultEmailSender(),
    private val chatRepository: ChatRepository = ExposedChatRepository(),
) {
    fun isAdmin(userId: Long): Boolean = userId in adminUserIds

    suspend fun block(blockerId: Long, blockedId: Long) = withContext(ioDispatcher) {
        if (blockerId == blockedId) throw ValidationException("Cannot block yourself")
        if (authRepository.findById(blockedId) == null) throw NotFoundException("User not found")
        repository.block(blockerId, blockedId)
    }

    suspend fun unblock(blockerId: Long, blockedId: Long) = withContext(ioDispatcher) {
        repository.unblock(blockerId, blockedId)
    }

    suspend fun blockedUserIds(userId: Long): BlockedUsersResponse = withContext(ioDispatcher) {
        BlockedUsersResponse(
            userIds = repository.blockedUserIds(userId),
            users = repository.blockedUsers(userId),
        )
    }

    suspend fun report(reporterId: Long, request: ReportRequest): ReportCreatedResponse =
        withContext(ioDispatcher) {
            val targetType = request.targetType.trim().uppercase()
            if (targetType !in TARGET_TYPES) {
                throw ValidationException("targetType must be one of ${TARGET_TYPES.joinToString(", ")}")
            }
            val reason = request.reason.trim().uppercase()
            if (reason !in REASONS) {
                throw ValidationException("reason must be one of ${REASONS.joinToString(", ")}")
            }
            val comment = request.comment?.trim()?.takeIf { it.isNotEmpty() }
            if (comment != null && comment.length > MAX_COMMENT_LENGTH) {
                throw ValidationException("comment must be at most $MAX_COMMENT_LENGTH characters")
            }
            when (targetType) {
                "ROUTE" -> if (routeRepository.findActiveById(request.targetId) == null) {
                    throw NotFoundException("Route not found")
                }
                "USER" -> if (authRepository.findById(request.targetId) == null) {
                    throw NotFoundException("User not found")
                }
                "MESSAGE" -> {
                    val routeId = request.routeId
                        ?: throw ValidationException("routeId is required for MESSAGE reports")
                    val access = chatRepository.access(routeId, reporterId)
                    if (access !is ChatRouteAccess.Allowed) throw NotFoundException("Message not found")
                    chatRepository.findById(routeId, request.targetId)
                        ?: throw NotFoundException("Message not found")
                }
            }
            val duplicate = repository.findOpenReportByReporter(reporterId, targetType, request.targetId)
            if (duplicate != null) return@withContext ReportCreatedResponse(duplicate.id)
            val id = repository.report(reporterId, targetType, request.targetId, reason, comment)
            notifyAdmins(id, targetType, request.targetId, reason, comment)
            if (targetType == "ROUTE") {
                val distinctReporters = repository.countDistinctOpenReportersSince(
                    targetType = "ROUTE",
                    targetId = request.targetId,
                    since = OffsetDateTime.now(ZoneOffset.UTC).minusHours(AUTO_HIDE_WINDOW_HOURS),
                )
                if (distinctReporters >= AUTO_HIDE_REPORTERS) {
                    val route = routeRepository.findActiveById(request.targetId)
                    if (route != null && route.visibility != "UNLISTED") {
                        routeRepository.update(
                            route.copy(
                                visibility = "UNLISTED",
                                version = route.version + 1,
                                updatedAt = OffsetDateTime.now(ZoneOffset.UTC),
                            )
                        )
                    }
                }
            }
            ReportCreatedResponse(id)
        }

    suspend fun listReports(
        adminId: Long,
        status: String?,
        limit: Int,
        offset: Int,
    ): ReportListResponse = withContext(ioDispatcher) {
        requireAdmin(adminId)
        val normalizedStatus = status?.trim()?.uppercase()?.takeIf { it.isNotEmpty() }
        if (normalizedStatus != null && normalizedStatus !in REPORT_STATUSES) {
            throw ValidationException("status must be one of ${REPORT_STATUSES.joinToString(", ")}")
        }
        if (limit !in 1..100) throw ValidationException("limit must be between 1 and 100")
        if (offset < 0) throw ValidationException("offset must be greater than or equal to 0")
        val records = repository.listReports(normalizedStatus, limit, offset)
        val items = records.map { record ->
            val targetTitle = when (record.targetType) {
                "ROUTE" -> routeRepository.findActiveById(record.targetId)?.title
                "USER" -> authRepository.findById(record.targetId)?.username
                "MESSAGE" -> "Сообщение #${record.targetId}"
                else -> null
            }
            record.toDto(targetTitle)
        }
        ReportListResponse(
            items = items,
            total = repository.countReports(normalizedStatus),
            limit = limit,
            offset = offset,
        )
    }

    suspend fun updateReport(
        adminId: Long,
        reportId: Long,
        request: UpdateReportRequest,
    ): ReportDto = withContext(ioDispatcher) {
        requireAdmin(adminId)
        val status = request.status.trim().uppercase()
        if (status !in setOf("DISMISSED", "ACTIONED")) {
            throw ValidationException("status must be DISMISSED or ACTIONED")
        }
        val report = repository.findReport(reportId) ?: throw NotFoundException("Report not found")
        if (!repository.updateReportStatus(reportId, status)) throw NotFoundException("Report not found")
        var targetTitle: String? = null
        if (status == "ACTIONED" && request.hideTarget && report.targetType == "ROUTE") {
            val route = routeRepository.findActiveById(report.targetId)
            if (route != null) {
                targetTitle = route.title
                if (route.visibility != "UNLISTED") {
                    routeRepository.update(
                        route.copy(
                            visibility = "UNLISTED",
                            version = route.version + 1,
                            updatedAt = OffsetDateTime.now(ZoneOffset.UTC),
                        )
                    )
                }
            }
        } else if (report.targetType == "ROUTE") {
            targetTitle = routeRepository.findActiveById(report.targetId)?.title
        } else if (report.targetType == "USER") {
            targetTitle = authRepository.findById(report.targetId)?.username
        }
        report.copy(status = status).toDto(targetTitle)
    }

    private fun requireAdmin(userId: Long) {
        if (!isAdmin(userId)) throw ForbiddenException("Admin access required")
    }

    private suspend fun notifyAdmins(
        reportId: Long,
        targetType: String,
        targetId: Long,
        reason: String,
        comment: String?,
    ) {
        val to = adminNotifyEmail ?: return
        val sender = emailSender ?: return
        val body = "Новая жалоба #$reportId\nТип: $targetType\nID объекта: $targetId\nПричина: $reason\nКомментарий: ${comment ?: "—"}\n"
        runCatching { sender.send(to, "Walk Together: новая жалоба #$reportId", body) }
    }

    private fun com.walkingtogether.features.safety.ReportRecord.toDto(targetTitle: String?): ReportDto =
        ReportDto(
            id = id,
            reporterId = reporterId,
            targetType = targetType,
            targetId = targetId,
            targetTitle = targetTitle,
            reason = reason,
            comment = comment,
            status = status,
            createdAt = createdAt.toString(),
        )

    private companion object {
        val TARGET_TYPES = setOf("ROUTE", "USER", "MESSAGE")
        val REASONS = setOf("SPAM", "ABUSE", "FAKE", "OTHER")
        const val MAX_COMMENT_LENGTH = 500
        const val AUTO_HIDE_REPORTERS = 3
        const val AUTO_HIDE_WINDOW_HOURS = 24L
        val REPORT_STATUSES = setOf("OPEN", "DISMISSED", "ACTIONED")
        fun adminIdsFromEnv(): Set<Long> = System.getenv("ADMIN_USER_IDS")
            ?.split(',')
            ?.mapNotNull { it.trim().toLongOrNull() }
            ?.toSet()
            .orEmpty()
    }
}
