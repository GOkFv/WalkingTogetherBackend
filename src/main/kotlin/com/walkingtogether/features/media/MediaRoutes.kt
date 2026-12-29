package com.walkingtogether.features.media

import com.walkingtogether.core.http.ValidationException
import com.walkingtogether.core.http.longQuery
import com.walkingtogether.core.http.requirePathId
import com.walkingtogether.core.http.requireUserId
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.PartData
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.call
import io.ktor.server.http.content.LocalFileContent
import io.ktor.server.request.receiveMultipart
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route

/**
 * `/api/v1/media` endpoints. `configureRouting` wraps them in `authenticate("auth-jwt")`.
 *
 * Upload is `multipart/form-data`: `file` (required), `kind` (optional PHOTO/VIDEO,
 * inferred from the file MIME type when omitted), optional `routeId`, `walkId`,
 * `peerId` (direct-chat photo recipient), `latitude`, `longitude`. The file is
 * streamed to disk and never buffered whole.
 */
fun Route.mediaRoutes(mediaService: MediaService) {
    route("/media") {

        post {
            val userId = call.requireUserId()
            // Early 413 by Content-Length; the exact per-kind limit is enforced
            // while the file part is streamed.
            mediaService.validateDeclaredContentLength(call.contentLength())

            val fields = mutableMapOf<String, String>()
            var staged: StagedUpload? = null
            try {
                // Ktor 3 applies `formFieldLimit` to every multipart part, including
                // the binary file part, so it must cover the largest allowed upload.
                // Form values are still capped by MAX_FIELD_VALUE_LENGTH below and
                // each file is streamed with its own per-kind limit in MediaService.
                val multipart = call.receiveMultipart(formFieldLimit = MAX_MULTIPART_PART_BYTES)
                while (true) {
                    val part = multipart.readPart() ?: break
                    try {
                        when (part) {
                            is PartData.FormItem -> {
                                val name = part.name
                                if (name != null && name in ALLOWED_FIELDS) {
                                    if (part.value.length > MAX_FIELD_VALUE_LENGTH) {
                                        throw ValidationException("Form field '$name' is too long")
                                    }
                                    fields[name] = part.value
                                }
                            }
                            is PartData.FileItem -> {
                                // Only the first `file` part is used; extra ones are discarded.
                                if (part.name == FILE_FIELD && staged == null) {
                                    staged = mediaService
                                        .stageUpload(part.provider(), fields["kind"])
                                        .copy(mimeType = part.headers[HttpHeaders.ContentType])
                                }
                            }
                            else -> Unit
                        }
                    } finally {
                        part.dispose()
                    }
                }

                val upload = staged ?: throw ValidationException("Multipart field 'file' is required")
                call.respond(HttpStatusCode.Created, mediaService.create(userId, fields, upload))
            } finally {
                staged?.let(mediaService::discardStaged)
            }
        }

        get {
            val userId = call.requireUserId()
            val routeId = call.longQuery("routeId")
            val walkId = call.longQuery("walkId")
            call.respond(mediaService.list(userId, routeId, walkId))
        }

        get("/{id}/content") {
            val userId = call.requireUserId()
            val id = call.requirePathId()
            val media = mediaService.content(userId, id)
            call.response.header(
                HttpHeaders.ContentDisposition,
                "inline; filename=\"${media.fileName}\"",
            )
            call.respond(LocalFileContent(media.file.toFile(), ContentType.parse(media.contentType)))
        }

        delete("/{id}") {
            val userId = call.requireUserId()
            val id = call.requirePathId()
            mediaService.delete(userId, id)
            call.respond(HttpStatusCode.NoContent)
        }
    }
}

private const val FILE_FIELD = "file"
private val ALLOWED_FIELDS = setOf("kind", "routeId", "walkId", "peerId", "latitude", "longitude")
private const val MAX_FIELD_VALUE_LENGTH = 1024
private const val MAX_MULTIPART_PART_BYTES =
    MediaLimits.DEFAULT_VIDEO_MAX_BYTES + 64L * 1024

private suspend fun ApplicationCall.contentLength(): Long? {
    request.headers[HttpHeaders.ContentLength]?.trim()?.toLongOrNull()?.let { return it }
    // Malformed Content-Length headers are rejected by the engine; nothing to check here.
    return null
}
