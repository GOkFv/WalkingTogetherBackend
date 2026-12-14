package com.walkingtogether.features.push

import com.walkingtogether.features.push.models.PushTokenDto
import com.walkingtogether.features.push.models.PushTokenListResponse
import com.walkingtogether.features.push.models.RegisterPushTokenRequest
import com.walkingtogether.features.push.models.RemovePushTokenRequest
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Push-token registration logic. Validation is pure ([PushTokenValidation]);
 * blocking JDBC calls run on [ioDispatcher] so Ktor handlers never block an
 * event-loop thread.
 */
class PushTokenService(
    private val repository: PushTokenRepository,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {

    /** Registers/updates the caller's token. `true` when a new row was inserted. */
    suspend fun register(userId: Long, request: RegisterPushTokenRequest): Boolean =
        withContext(ioDispatcher) {
            val input = PushTokenValidation.validateRegister(request)
            repository.upsertToken(userId, input.token, input.platform)
        }

    /** Removes the token only when it belongs to [userId]; idempotent. */
    suspend fun remove(userId: Long, request: RemovePushTokenRequest): Boolean =
        withContext(ioDispatcher) {
            repository.removeToken(userId, PushTokenValidation.validateRemove(request))
        }

    /** Caller's own tokens only (never another user's). */
    suspend fun list(userId: Long): PushTokenListResponse = withContext(ioDispatcher) {
        val items = repository.listTokens(userId).map { it.toDto() }
        PushTokenListResponse(count = items.size, items = items)
    }
}

internal fun PushTokenRecord.toDto(): PushTokenDto = PushTokenDto(
    id = id,
    token = token,
    platform = platform,
    createdAt = createdAt.toString(),
    updatedAt = updatedAt.toString(),
)
