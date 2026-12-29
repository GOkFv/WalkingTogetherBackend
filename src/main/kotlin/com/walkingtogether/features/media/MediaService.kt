package com.walkingtogether.features.media

import com.walkingtogether.core.http.ForbiddenException
import com.walkingtogether.core.http.NotFoundException
import com.walkingtogether.core.http.PayloadTooLargeException
import com.walkingtogether.core.http.ValidationException
import com.walkingtogether.features.friends.ExposedFriendRepository
import com.walkingtogether.features.friends.FriendRepository
import com.walkingtogether.features.media.models.MediaDto
import com.walkingtogether.features.media.models.MediaListResponse
import com.walkingtogether.features.routes.RouteRepository
import com.walkingtogether.features.walks.WalkRepository
import com.walkingtogether.features.participants.ExposedParticipantRepository
import com.walkingtogether.features.participants.ParticipantRepository
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Path
import java.time.OffsetDateTime
import java.time.ZoneOffset

/** A resolved media file ready to be streamed back to its owner. */
data class MediaContent(
    val record: MediaRecord,
    val file: Path,
    val contentType: String,
    val fileName: String,
)

/**
 * User media business logic: ownership checks, size limits, disk staging and
 * persistence. Blocking filesystem/JDBC work runs on [ioDispatcher].
 *
 * Access rules (MVP):
 *  - `POST` with `routeId`: the route must be active and the current user its
 *    owner or participant. `walkId`: the walk must be active and owned by the
 *    current user.
 *  - `POST` with `peerId`: a direct-chat photo. Only `kind=PHOTO`, the current
 *    user and the peer must be friends; stored with `direct_peer_id` and no
 *    route/walk link. The peer may read the content, nobody else.
 *  - listing/content/delete: only the media owner; other users get 403, missing
 *    or soft-deleted media is 404. Content additionally allows the direct-chat
 *    peer (`direct_peer_id`) and existing route members for route media.
 */
class MediaService(
    private val repository: MediaRepository,
    private val storage: MediaStorage,
    private val routeRepository: RouteRepository,
    private val walkRepository: WalkRepository,
    private val participantRepository: ParticipantRepository = ExposedParticipantRepository(),
    private val friendRepository: FriendRepository = ExposedFriendRepository(),
    private val limits: MediaLimits = MediaLimits(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> OffsetDateTime = { OffsetDateTime.now(ZoneOffset.UTC) },
) {

    /**
     * Cheap early rejection by the declared `Content-Length`. Multipart framing
     * adds some bytes around the file, so a small overhead allowance is applied;
     * the exact per-kind limit is enforced while the file part is streamed.
     */
    fun validateDeclaredContentLength(contentLength: Long?) {
        if (contentLength == null || contentLength <= 0) return
        val maxTransferBytes = maxOf(limits.photoMaxBytes, limits.videoMaxBytes) + MULTIPART_OVERHEAD_BYTES
        if (contentLength > maxTransferBytes) {
            throw PayloadTooLargeException("Upload exceeds the maximum allowed size")
        }
    }

    /**
     * Streams a multipart file part into a temp file, counting bytes as they
     * arrive. The channel is never buffered fully in memory.
     */
    suspend fun stageUpload(channel: ByteReadChannel, kindHint: String?): StagedUpload {
        val limit = limits.stagingLimitForKindHint(kindHint)
        val tempFile = storage.createTempFile()
        try {
            val size = withContext(ioDispatcher) {
                var total = 0L
                val buffer = ByteArray(BUFFER_SIZE)
                Files.newOutputStream(tempFile).buffered().use { output ->
                    while (true) {
                        val read = channel.readAvailable(buffer, 0, buffer.size)
                        if (read == -1) break
                        if (read == 0) continue
                        total += read
                        if (total > limit) {
                            throw PayloadTooLargeException(
                                "Uploaded file exceeds the maximum allowed size",
                            )
                        }
                        output.write(buffer, 0, read)
                    }
                }
                total
            }
            return StagedUpload(tempFile, size)
        } catch (t: Throwable) {
            storage.deleteTemp(tempFile)
            throw t
        }
    }

    /**
     * Validates metadata/ownership, moves the staged file into `{root}/{userId}`
     * and inserts the row. On any failure the staged (or already moved) file is
     * removed so no orphan file or row is left behind.
     */
    suspend fun create(userId: Long, fields: Map<String, String>, upload: StagedUpload): MediaDto {
        try {
            return withContext(ioDispatcher) {
                val parsed = MediaValidation.parseUpload(fields, upload.mimeType)
                if (upload.sizeBytes <= 0L) {
                    throw ValidationException("Media file must not be empty")
                }
                if (upload.sizeBytes > limits.maxBytesFor(parsed.kind)) {
                    throw PayloadTooLargeException(
                        "Uploaded ${parsed.kind.lowercase()} exceeds the maximum allowed size",
                    )
                }

                requireOwnedReferences(userId, parsed)

                val relativePath = storage.commit(upload.tempFile, userId, parsed.extension)
                try {
                    repository.create(
                        NewMedia(
                            userId = userId,
                            routeId = parsed.routeId,
                            walkId = parsed.walkId,
                            directPeerId = parsed.peerId,
                            kind = parsed.kind,
                            storagePath = relativePath,
                            mimeType = parsed.mimeType,
                            sizeBytes = upload.sizeBytes,
                            latitude = parsed.latitude,
                            longitude = parsed.longitude,
                        ),
                    ).toDto()
                } catch (t: Throwable) {
                    storage.delete(relativePath)
                    throw t
                }
            }
        } finally {
            storage.deleteTemp(upload.tempFile)
        }
    }

    suspend fun list(userId: Long, routeId: Long?, walkId: Long?): MediaListResponse =
        withContext(ioDispatcher) {
            if (routeId != null && routeId <= 0) {
                throw ValidationException("Query parameter 'routeId' must be a positive integer")
            }
            if (walkId != null && walkId <= 0) {
                throw ValidationException("Query parameter 'walkId' must be a positive integer")
            }
            MediaListResponse(repository.listByUser(userId, routeId, walkId).map { it.toDto() })
        }

    /** Owner-only metadata + file lookup for `GET /media/{id}/content`. */
    suspend fun content(userId: Long, id: Long): MediaContent = withContext(ioDispatcher) {
        val record = repository.findActiveById(id) ?: throw mediaNotFound()
        if (record.userId != userId) {
            val routeId = record.routeId
            // A direct-chat photo is readable by its recipient; route media keeps
            // the existing route-member rule. Plain media stays owner-only.
            val allowed = record.directPeerId == userId || if (routeId != null) {
                val route = routeRepository.findActiveById(routeId)
                route != null && (route.creatorId == userId ||
                    participantRepository.listParticipants(routeId).any { it.userId == userId })
            } else false
            if (!allowed) throw ForbiddenException("Only the media owner can access this media")
        }
        val file = storage.resolve(record.storagePath) ?: throw mediaFileNotFound()
        if (!Files.isRegularFile(file)) throw mediaFileNotFound()
        MediaContent(
            record = record,
            file = file,
            contentType = record.mimeType ?: "application/octet-stream",
            fileName = fileNameFor(record),
        )
    }

    /**
     * Soft-deletes the row and removes its file from disk. If the file is already
     * missing/unremovable the row is still deleted; the orphan file is logged by
     * id only (never by path or content).
     */
    suspend fun delete(userId: Long, id: Long) {
        withContext(ioDispatcher) {
            val record = repository.findActiveById(id) ?: throw mediaNotFound()
            requireOwner(record, userId)
            if (!repository.softDelete(id, clock())) throw mediaNotFound()
            if (!storage.delete(record.storagePath)) {
                log.warn("Media file was not removed for id={}", id)
            }
        }
    }

    /** Removes a staged temp file after a failed request (safe after commit too). */
    fun discardStaged(upload: StagedUpload) {
        storage.deleteTemp(upload.tempFile)
    }

    private suspend fun requireOwnedReferences(userId: Long, parsed: ParsedMediaUpload) {
        parsed.routeId?.let { routeId ->
            val route = routeRepository.findActiveById(routeId) ?: throw NotFoundException("Route not found")
            val allowed = route.creatorId == userId ||
                participantRepository.listParticipants(routeId).any { it.userId == userId }
            if (!allowed) {
                throw ForbiddenException("Only route members can attach media to this route")
            }
        }
        parsed.walkId?.let { walkId ->
            val walk = walkRepository.findActiveById(walkId) ?: throw NotFoundException("Walk not found")
            if (walk.userId != userId) {
                throw ForbiddenException("Only the walk owner can attach media to this walk")
            }
        }
        parsed.peerId?.let { peerId ->
            // Direct-chat photos: only friends, never self, and never mixed with
            // route/walk attachment (MediaValidation enforces the latter).
            if (peerId == userId || !friendRepository.areFriends(userId, peerId)) {
                throw ForbiddenException("Only friends can receive direct photos")
            }
        }
    }

    private fun requireOwner(record: MediaRecord, userId: Long) {
        if (record.userId != userId) {
            throw ForbiddenException("Only the media owner can access this media")
        }
    }

    private fun fileNameFor(record: MediaRecord): String {
        val extension = record.storagePath.substringAfterLast('.', "bin").lowercase()
        val safeExtension = extension.takeIf { SAFE_EXTENSION.matches(it) } ?: "bin"
        return "media-${record.id}.$safeExtension"
    }

    private fun mediaNotFound() = NotFoundException("Media not found")

    private fun mediaFileNotFound() = NotFoundException("Media file not found")

    private companion object {
        val log = LoggerFactory.getLogger(MediaService::class.java)

        const val BUFFER_SIZE = 64 * 1024

        /** Multipart boundaries/headers/fields allowance for the Content-Length pre-check. */
        const val MULTIPART_OVERHEAD_BYTES = 64L * 1024

        val SAFE_EXTENSION = Regex("^[a-z0-9]{1,8}$")
    }
}

internal fun MediaRecord.toDto(): MediaDto = MediaDto(
    id = id,
    kind = kind,
    routeId = routeId,
    walkId = walkId,
    url = "/api/v1/media/$id/content",
    mimeType = mimeType,
    sizeBytes = sizeBytes,
    latitude = latitude,
    longitude = longitude,
    createdAt = createdAt.toString(),
)
