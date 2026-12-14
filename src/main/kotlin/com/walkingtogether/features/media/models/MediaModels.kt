package com.walkingtogether.features.media.models

import kotlinx.serialization.Serializable

/** Public representation of a stored user media item. */
@Serializable
data class MediaDto(
    val id: Long,
    val kind: String,
    val routeId: Long? = null,
    val walkId: Long? = null,
    val url: String,
    val mimeType: String? = null,
    val sizeBytes: Long? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val createdAt: String,
)

@Serializable
data class MediaListResponse(
    val items: List<MediaDto>,
)
