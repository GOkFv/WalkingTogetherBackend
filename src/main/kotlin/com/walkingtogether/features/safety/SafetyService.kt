package com.walkingtogether.features.safety

import com.walkingtogether.core.http.NotFoundException
import com.walkingtogether.core.http.ValidationException
import com.walkingtogether.features.auth.AuthRepository
import com.walkingtogether.features.auth.ExposedAuthRepository
import com.walkingtogether.features.routes.ExposedRouteRepository
import com.walkingtogether.features.routes.RouteRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Жалобы на UGC и блокировки. Модерация самих жалоб — следующий этап (статус OPEN). */
class SafetyService(
    private val repository: SafetyRepository = ExposedSafetyRepository(),
    private val authRepository: AuthRepository = ExposedAuthRepository(),
    private val routeRepository: RouteRepository = ExposedRouteRepository(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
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
            }
            val id = repository.report(reporterId, targetType, request.targetId, reason, comment)
            ReportCreatedResponse(id)
        }

    private companion object {
        val TARGET_TYPES = setOf("ROUTE", "USER")
        val REASONS = setOf("SPAM", "ABUSE", "FAKE", "OTHER")
        const val MAX_COMMENT_LENGTH = 500
    }
}
