package com.walkingtogether.features.places

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Photo credit fields required by the Wikimedia Commons licence of the lead image. */
@Serializable
data class PlacePhotoDto(
    val url: String,
    val author: String = "",
    val license: String = "",
    val licenseUrl: String? = null,
    val sourceUrl: String? = null,
)

@Serializable
data class PlaceDto(
    val id: String,
    val category: String,
    val title: String,
    val subtitle: String,
    val description: String,
    val latitude: Double,
    val longitude: Double,
    val tags: List<String> = emptyList(),
    val photo: PlacePhotoDto? = null,
    val sourceUrl: String? = null,
)

@Serializable
data class PlaceRouteDto(
    val id: String,
    val title: String,
    val subtitle: String,
    val description: String,
    val stopPlaceIds: List<String>,
    val distanceKm: Double,
    val durationMinutes: Int,
    val tags: List<String> = emptyList(),
)

/** A scenario-based selection for meet-ups ("для свидания", "с детьми", "если дождь"). */
@Serializable
data class MeetingCollectionDto(
    val id: String,
    val title: String,
    val emoji: String,
    val subtitle: String,
    val tip: String,
    val placeIds: List<String>,
)

@Serializable
data class PlacesFeedResponse(
    val city: String,
    val updatedAt: String,
    val places: List<PlaceDto>,
    val routes: List<PlaceRouteDto>,
    val meetingCollections: List<MeetingCollectionDto>,
)

/**
 * Server-driven editorial content for the "Места" feed. Keeping it here (not in
 * the APK) means new places/collections can be shipped without an Android release
 * — only a backend redeploy is needed.
 */
object PlacesContent {

    private val json = Json { ignoreUnknownKeys = true }
    private val imageName = Regex("[a-z0-9-]+\\.jpg")

    val feed: PlacesFeedResponse by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        val stream = PlacesContent::class.java.classLoader
            .getResourceAsStream("places/feed.json")
            ?: error("places/feed.json is missing from resources")
        stream.use {
            json.decodeFromString<PlacesFeedResponse>(it.readBytes().decodeToString())
        }
    }

    private val regionFeeds = mutableMapOf<String, PlacesFeedResponse?>()

    /** Regional editorial feeds. Existing SPb feed is the default; unknown regions are empty. */
    fun feedFor(regionId: String?): PlacesFeedResponse? {
        val key = (regionId?.trim()?.uppercase()?.takeIf { it.isNotEmpty() } ?: "SPB_LO")
        if (key == "SPB_LO") return feed
        if (!Regex("^[A-Z0-9_-]{2,24}$").matches(key)) return null
        val resourceKey = key.lowercase()
        synchronized(regionFeeds) {
            if (regionFeeds.containsKey(resourceKey)) return regionFeeds[resourceKey]
            val loaded = PlacesContent::class.java.classLoader
                .getResourceAsStream("places/feeds/$resourceKey.json")
                ?.use { json.decodeFromString<PlacesFeedResponse>(it.readBytes().decodeToString()) }
            regionFeeds[resourceKey] = loaded
            return loaded
        }
    }

    /** Returns JPEG bytes for a whitelisted resource name, or null for anything else. */
    fun placeImage(name: String): ByteArray? {
        if (!imageName.matches(name)) return null
        val stream = PlacesContent::class.java.classLoader
            .getResourceAsStream("place_images/$name")
            ?: return null
        return stream.use { it.readBytes() }
    }
}
