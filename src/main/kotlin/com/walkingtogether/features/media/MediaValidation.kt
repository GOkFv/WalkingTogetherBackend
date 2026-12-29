package com.walkingtogether.features.media

import com.walkingtogether.core.http.ValidationException

/** Size limits for user media. Defaults: photo ≤ 25 MB, video ≤ 200 MB. */
data class MediaLimits(
    val photoMaxBytes: Long = DEFAULT_PHOTO_MAX_BYTES,
    val videoMaxBytes: Long = DEFAULT_VIDEO_MAX_BYTES,
) {
    init {
        require(photoMaxBytes > 0) { "photoMaxBytes must be positive" }
        require(videoMaxBytes > 0) { "videoMaxBytes must be positive" }
    }

    fun maxBytesFor(kind: String): Long =
        if (kind == MediaValidation.KIND_VIDEO) videoMaxBytes else photoMaxBytes

    /**
     * Limit used while streaming a file part. The `kind` form field may arrive
     * after the file, so when it is not known yet the largest limit is applied;
     * the effective per-kind limit is re-checked once all fields are parsed.
     */
    fun stagingLimitForKindHint(rawKind: String?): Long = when (rawKind?.trim()?.uppercase()) {
        MediaValidation.KIND_PHOTO -> photoMaxBytes
        MediaValidation.KIND_VIDEO -> videoMaxBytes
        else -> maxOf(photoMaxBytes, videoMaxBytes)
    }

    companion object {
        const val DEFAULT_PHOTO_MAX_BYTES = 25L * 1024 * 1024
        const val DEFAULT_VIDEO_MAX_BYTES = 200L * 1024 * 1024
    }
}

/** Validated multipart metadata of one upload. */
data class ParsedMediaUpload(
    val kind: String,
    val mimeType: String?,
    val extension: String,
    val routeId: Long?,
    val walkId: Long?,
    val latitude: Double?,
    val longitude: Double?,
    /** Direct-message recipient for a chat photo; null for regular media. */
    val peerId: Long? = null,
)

/**
 * Pure validation of media metadata. Only a whitelist of well-known photo/video
 * MIME types is accepted; the stored file extension is derived from that
 * whitelist (never from the client-supplied original file name).
 */
object MediaValidation {

    const val KIND_PHOTO = "PHOTO"
    const val KIND_VIDEO = "VIDEO"

    private val PHOTO_MIME_TYPES = setOf(
        "image/jpeg",
        "image/jpg",
        "image/png",
        "image/webp",
        "image/gif",
        "image/heic",
        "image/heif",
        "image/avif",
        "image/bmp",
        "image/tiff",
    )

    private val VIDEO_MIME_TYPES = setOf(
        "video/mp4",
        "video/quicktime",
        "video/webm",
        "video/3gpp",
        "video/3gpp2",
        "video/x-matroska",
        "video/mpeg",
        "video/x-msvideo",
        "video/x-m4v",
    )

    private val MIME_REGEX =
        Regex("^[a-z0-9][a-z0-9!#$&^_.+-]{0,63}/[a-z0-9][a-z0-9!#$&^_.+-]{0,63}$")

    private val SIMPLE_EXTENSION = Regex("^[a-z0-9]{1,8}$")

    /**
     * Parses and validates the multipart form fields plus the MIME type declared
     * for the file part. Throws [ValidationException] (400) on bad input.
     */
    fun parseUpload(fields: Map<String, String>, rawMimeType: String?): ParsedMediaUpload {
        val declaredKind = fields["kind"]?.trim()?.takeIf { it.isNotEmpty() }?.uppercase()
        if (declaredKind != null && declaredKind != KIND_PHOTO && declaredKind != KIND_VIDEO) {
            throw ValidationException("Field 'kind' must be PHOTO or VIDEO")
        }

        val mimeType = normalizeMime(rawMimeType)
        if (mimeType == "application/octet-stream" && declaredKind == null) {
            throw ValidationException(
                "Field 'kind' is required when the file MIME type is not image/* or video/*",
            )
        }

        val kind = declaredKind ?: when {
            mimeType == null -> throw ValidationException(
                "Field 'kind' is required unless the file MIME type is image/* or video/*",
            )
            mimeType in PHOTO_MIME_TYPES -> KIND_PHOTO
            mimeType in VIDEO_MIME_TYPES -> KIND_VIDEO
            else -> throw ValidationException("Unsupported media type")
        }

        when (kind) {
            KIND_PHOTO -> if (mimeType != null && mimeType != "application/octet-stream" && mimeType !in PHOTO_MIME_TYPES) {
                throw ValidationException("MIME type does not match kind PHOTO")
            }
            KIND_VIDEO -> if (mimeType != null && mimeType != "application/octet-stream" && mimeType !in VIDEO_MIME_TYPES) {
                throw ValidationException("MIME type does not match kind VIDEO")
            }
        }

        val routeId = parseOptionalId("routeId", fields["routeId"])
        val walkId = parseOptionalId("walkId", fields["walkId"])
        val peerId = parseOptionalId("peerId", fields["peerId"])
        if (peerId != null) {
            if (kind != KIND_PHOTO) {
                throw ValidationException("Field 'peerId' is only allowed for kind PHOTO")
            }
            if (routeId != null || walkId != null) {
                throw ValidationException("Field 'peerId' cannot be combined with 'routeId' or 'walkId'")
            }
        }
        val latitude = parseOptionalCoordinate("latitude", fields["latitude"], -90.0, 90.0)
        val longitude = parseOptionalCoordinate("longitude", fields["longitude"], -180.0, 180.0)
        if ((latitude == null) != (longitude == null)) {
            throw ValidationException("Fields 'latitude' and 'longitude' must be provided together")
        }

        return ParsedMediaUpload(
            kind = kind,
            mimeType = mimeType,
            extension = extensionFor(mimeType),
            routeId = routeId,
            walkId = walkId,
            latitude = latitude,
            longitude = longitude,
            peerId = peerId,
        )
    }

    /** Lower-cases a MIME header, drops parameters and rejects anything unusual. */
    fun normalizeMime(raw: String?): String? {
        val base = raw?.substringBefore(';')?.trim()?.lowercase() ?: return null
        if (base.isEmpty() || base.length > 100) return null
        return base.takeIf { MIME_REGEX.matches(it) }
    }

    /** Safe file extension derived from the MIME whitelist; `bin` when unknown. */
    fun extensionFor(mimeType: String?): String {
        if (mimeType == null) return "bin"
        return when (mimeType) {
            "image/jpeg", "image/jpg" -> "jpg"
            "image/png" -> "png"
            "image/webp" -> "webp"
            "image/gif" -> "gif"
            "image/heic" -> "heic"
            "image/heif" -> "heif"
            "image/avif" -> "avif"
            "image/bmp" -> "bmp"
            "image/tiff" -> "tiff"
            "video/mp4" -> "mp4"
            "video/quicktime" -> "mov"
            "video/webm" -> "webm"
            "video/3gpp" -> "3gp"
            "video/3gpp2" -> "3g2"
            "video/x-matroska" -> "mkv"
            "video/mpeg" -> "mpeg"
            "video/x-msvideo" -> "avi"
            "video/x-m4v" -> "m4v"
            else -> mimeType.substringAfter('/', "").takeIf { SIMPLE_EXTENSION.matches(it) } ?: "bin"
        }
    }

    private fun parseOptionalId(fieldName: String, raw: String?): Long? {
        val value = raw?.trim().orEmpty()
        if (value.isEmpty()) return null
        return value.toLongOrNull()?.takeIf { it > 0 }
            ?: throw ValidationException("Field '$fieldName' must be a positive integer")
    }

    private fun parseOptionalCoordinate(
        fieldName: String,
        raw: String?,
        min: Double,
        max: Double,
    ): Double? {
        val value = raw?.trim().orEmpty()
        if (value.isEmpty()) return null
        val parsed = value.toDoubleOrNull()
        if (parsed == null || !parsed.isFinite() || parsed < min || parsed > max) {
            throw ValidationException("Field '$fieldName' must be a number between $min and $max")
        }
        return parsed
    }
}
