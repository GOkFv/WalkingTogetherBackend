package com.walkingtogether.features.game

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** JSON settings matching the server-wide serialization conventions (optional nulls omitted). */
internal val GameJson: Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
}

object GameMode {
    const val WALK = "WALK"
    const val BIKE = "BIKE"
    val ALL: Set<String> = setOf(WALK, BIKE)
}

object GameStatus {
    const val ACTIVE = "ACTIVE"
    const val FINISHED = "FINISHED"
}

object GameFinishReason {
    const val USER_FINISHED = "USER_FINISHED"
    const val OUTSIDE_CITY = "OUTSIDE_CITY"
}

object GameEventType {
    const val BOT_CAUGHT = "BOT_CAUGHT"
    const val NEW_BATCH = "NEW_BATCH"
}

/**
 * Game rules shared by the service and tests. Values are fixed by the product
 * contract: 5 bots per batch, catch radius 30 m, walking 4–5 km/h, bike 12–15 km/h.
 */
object GameRules {
    const val BOTS_PER_BATCH = 5
    const val CATCH_RADIUS_METERS = 30.0
    const val BOT_POINTS = 100

    const val WALK_SPEED_MIN_KMH = 4.0
    const val WALK_SPEED_MAX_KMH = 5.0
    const val BIKE_SPEED_MIN_KMH = 12.0
    const val BIKE_SPEED_MAX_KMH = 15.0

    const val SPAWN_MIN_METERS = 150.0
    const val SPAWN_MAX_METERS = 450.0
    const val LEG_MIN_METERS = 200.0
    const val LEG_MAX_METERS = 500.0
    const val TURN_PAUSE_MIN_SECONDS = 1.0
    const val TURN_PAUSE_MAX_SECONDS = 2.0

    const val LEASH_BIAS_METERS = 600.0
    const val LEASH_RESPAWN_METERS = 1000.0
    const val RESPAWN_MIN_METERS = 150.0
    const val RESPAWN_MAX_METERS = 500.0

    const val OUTSIDE_CITY_FINISH_SECONDS = 60L
    const val ACTIVE_STALE_SECONDS = 6L * 60L * 60L

    const val SPAWN_ATTEMPTS = 40
    const val LEG_ATTEMPTS = 12
    const val MIN_SPAWN_SEPARATION_METERS = 40.0
    const val MAX_SIMULATED_LEGS = 30

    /** Fixed bot roster: same names/colors in every batch (order = slot 0..4). */
    val BOT_NAMES: List<String> = listOf("Канашнабл", "Чиболото", "Кракозабрь", "Грандль", "Юань-3")
    val BOT_COLORS: List<String> = listOf("#E4574C", "#3FA66B", "#3C7DD9", "#F2A33A", "#8B5CF6")

    fun speedRangeKmh(mode: String): ClosedFloatingPointRange<Double> = when (mode) {
        GameMode.BIKE -> BIKE_SPEED_MIN_KMH..BIKE_SPEED_MAX_KMH
        else -> WALK_SPEED_MIN_KMH..WALK_SPEED_MAX_KMH
    }
}

// ---------------------------------------------------------------------------
// Requests
// ---------------------------------------------------------------------------

@Serializable
data class StartGameRequest(
    val mode: String = "",
    val latitude: Double? = null,
    val longitude: Double? = null,
)

@Serializable
data class GameLocationRequest(
    val latitude: Double? = null,
    val longitude: Double? = null,
)

/** Optional body of `POST /sessions/{id}/finish`: both coordinates or none. */
@Serializable
data class FinishGameRequest(
    val latitude: Double? = null,
    val longitude: Double? = null,
)

// ---------------------------------------------------------------------------
// Responses (field names are part of the Android GameApi contract)
// ---------------------------------------------------------------------------

@Serializable
data class GameBotDto(
    val id: Long,
    val name: String,
    val color: String,
    val latitude: Double,
    val longitude: Double,
    val speedKmh: Double,
)

@Serializable
data class GameEventDto(
    val type: String,
    val botId: Long? = null,
    val botName: String? = null,
    val points: Int = 0,
    val batch: Int? = null,
)

@Serializable
data class GameStateDto(
    val sessionId: Long,
    val mode: String,
    val status: String,
    val startedAt: String,
    val finishedAt: String? = null,
    val batch: Int,
    val distanceMeters: Double,
    val botsCaught: Int,
    val score: Int,
    val catchRadiusMeters: Double,
    val outsideCity: Boolean,
    val bots: List<GameBotDto> = emptyList(),
    val events: List<GameEventDto> = emptyList(),
)

@Serializable
data class GameResultDto(
    val sessionId: Long,
    val mode: String,
    val status: String,
    val startedAt: String,
    val finishedAt: String,
    val distanceMeters: Double,
    val botsCaught: Int,
    val distancePoints: Int,
    val botPoints: Int,
    val score: Int,
    val totalScore: Long,
    val gamesPlayed: Int,
    val botsCaughtTotal: Int,
    val rank: Int? = null,
    val totalPlayers: Int = 0,
    val finishReason: String = GameFinishReason.USER_FINISHED,
)

@Serializable
data class GameProfileDto(
    val totalScore: Long,
    val totalDistanceMeters: Double,
    val botsCaught: Int,
    val gamesPlayed: Int,
    val rank: Int? = null,
    val totalPlayers: Int = 0,
)

@Serializable
data class GameLeaderboardEntry(
    val rank: Int,
    val userId: Long,
    val username: String,
    val totalScore: Long,
    val botsCaught: Int,
    val gamesPlayed: Int,
)

@Serializable
data class GameLeaderboardDto(
    val items: List<GameLeaderboardEntry> = emptyList(),
    val me: GameLeaderboardEntry? = null,
    val totalPlayers: Int = 0,
)

/** Start outcome: a fresh session is HTTP 201, a resumed active one is HTTP 200. */
data class StartGameOutcome(
    val state: GameStateDto,
    val created: Boolean,
)
