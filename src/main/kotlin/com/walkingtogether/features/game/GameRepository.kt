package com.walkingtogether.features.game

import com.walkingtogether.core.database.isUniqueViolation
import com.walkingtogether.features.auth.table.Users
import org.jetbrains.exposed.dao.id.EntityID
import org.jetbrains.exposed.dao.id.LongIdTable
import org.jetbrains.exposed.exceptions.ExposedSQLException
import org.jetbrains.exposed.sql.ReferenceOption
import org.jetbrains.exposed.sql.SortOrder
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.SqlExpressionBuilder.isNull
import org.jetbrains.exposed.sql.Table
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.insert
import org.jetbrains.exposed.sql.insertAndGetId
import org.jetbrains.exposed.sql.json.jsonb
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.transactions.transaction
import org.jetbrains.exposed.sql.update
import org.jetbrains.exposed.sql.javatime.timestampWithTimeZone
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlin.math.floor
import kotlin.math.max

// ---------------------------------------------------------------------------
// Internal records (not serializable: API shapes live in GameModels.kt)
// ---------------------------------------------------------------------------

data class GameSession(
    val id: Long,
    val userId: Long,
    val mode: String,
    val status: String,
    val startedAt: OffsetDateTime,
    val finishedAt: OffsetDateTime? = null,
    val lastLocationAt: OffsetDateTime? = null,
    /** Last accepted IN-CITY point, used for distance and bot leash. */
    val lastLat: Double? = null,
    val lastLon: Double? = null,
    /** Set while the user is outside the city; cleared on re-entry. */
    val outsideSince: OffsetDateTime? = null,
    val distanceMeters: Double = 0.0,
    val botsCaught: Int = 0,
    val batch: Int = 1,
    val score: Int = 0,
    val finishReason: String? = null,
    /** Immutable result snapshot written at finish; repeat finish returns it as is. */
    val result: GameResultDto? = null,
)

data class GameBot(
    val id: Long,
    val sessionId: Long,
    val batch: Int,
    val slot: Int,
    val name: String,
    val color: String,
    val speedKmh: Double,
    val latitude: Double,
    val longitude: Double,
    val leg: BotLegPath? = null,
    val legDistanceMeters: Double = 0.0,
    val legStartedAt: OffsetDateTime? = null,
    /** Movement along the leg ends at `legStartedAt + distance/speed`, then pauses until this instant. */
    val pauseUntil: OffsetDateTime? = null,
    val caughtAt: OffsetDateTime? = null,
)

/** New bot row before the DB assigns an id. */
data class NewGameBot(
    val sessionId: Long,
    val batch: Int,
    val slot: Int,
    val name: String,
    val color: String,
    val speedKmh: Double,
    val latitude: Double,
    val longitude: Double,
    val leg: BotLegPath? = null,
    val legDistanceMeters: Double = 0.0,
    val legStartedAt: OffsetDateTime? = null,
    val pauseUntil: OffsetDateTime? = null,
)

data class GamePlayerStats(
    val userId: Long,
    val username: String,
    val totalScore: Long,
    val totalDistanceMeters: Double,
    val botsCaught: Int,
    val gamesPlayed: Int,
    val updatedAt: OffsetDateTime,
)

data class FinishGameOutcome(
    val result: GameResultDto,
    val alreadyFinished: Boolean,
)

/** Pure scoring/ranking rules shared by the Exposed repository and in-memory tests. */
object GameScoring {
    fun distancePoints(distanceMeters: Double): Int {
        if (!distanceMeters.isFinite() || distanceMeters <= 0.0) return 0
        return floor(distanceMeters).coerceAtMost(Int.MAX_VALUE.toDouble()).toInt()
    }

    fun botPoints(botsCaught: Int): Int {
        val raw = max(0, botsCaught).toLong() * GameRules.BOT_POINTS
        return raw.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    fun score(distanceMeters: Double, botsCaught: Int): Int {
        val raw = distancePoints(distanceMeters).toLong() + botPoints(botsCaught).toLong()
        return raw.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    /**
     * Leaderboard order: totalScore desc, botsCaught desc, updatedAt asc, userId asc.
     * Only players with at least one finished game are ranked.
     */
    fun rankPlayers(players: List<GamePlayerStats>): List<GamePlayerStats> =
        players
            .filter { it.gamesPlayed > 0 }
            .sortedWith(
                compareByDescending<GamePlayerStats> { it.totalScore }
                    .thenByDescending { it.botsCaught }
                    .thenBy { it.updatedAt }
                    .thenBy { it.userId },
            )

    fun leaderboardEntry(rank: Int, player: GamePlayerStats): GameLeaderboardEntry =
        GameLeaderboardEntry(
            rank = rank,
            userId = player.userId,
            username = player.username,
            totalScore = player.totalScore,
            botsCaught = player.botsCaught,
            gamesPlayed = player.gamesPlayed,
        )
}

// ---------------------------------------------------------------------------
// Tables (schema owned by Flyway V33__game.sql)
// ---------------------------------------------------------------------------

object GameSessionsTable : LongIdTable("game_sessions", "id") {
    val userId = reference("user_id", Users, onDelete = ReferenceOption.CASCADE)
    val mode = varchar("mode", 8)
    val status = varchar("status", 16)
    val startedAt = timestampWithTimeZone("started_at")
    val finishedAt = timestampWithTimeZone("finished_at").nullable()
    val lastLocationAt = timestampWithTimeZone("last_location_at").nullable()
    val lastLat = double("last_lat").nullable()
    val lastLon = double("last_lon").nullable()
    val outsideSince = timestampWithTimeZone("outside_since").nullable()
    val distanceMeters = double("distance_meters").default(0.0)
    val botsCaught = integer("bots_caught").default(0)
    val batch = integer("batch").default(1)
    val score = integer("score").default(0)
    val finishReason = varchar("finish_reason", 32).nullable()
    val resultJson = jsonb<GameResultDto>("result_json", GameJson, GameResultDto.serializer()).nullable()
    val createdAt = timestampWithTimeZone("created_at")
    val updatedAt = timestampWithTimeZone("updated_at")
}

object GameBotsTable : LongIdTable("game_bots", "id") {
    val sessionId = reference("session_id", GameSessionsTable, onDelete = ReferenceOption.CASCADE)
    val batch = integer("batch")
    val slot = integer("slot")
    val name = varchar("name", 64)
    val color = varchar("color", 16)
    val speedKmh = double("speed_kmh")
    val latitude = double("latitude")
    val longitude = double("longitude")
    val legGeometry = jsonb<BotLegPath>("leg_geometry", GameJson, BotLegPath.serializer()).nullable()
    val legDistanceMeters = double("leg_distance_meters").default(0.0)
    val legStartedAt = timestampWithTimeZone("leg_started_at").nullable()
    val pauseUntil = timestampWithTimeZone("pause_until").nullable()
    val caughtAt = timestampWithTimeZone("caught_at").nullable()
    val createdAt = timestampWithTimeZone("created_at")
    val updatedAt = timestampWithTimeZone("updated_at")
}

object UserGameStatsTable : Table("user_game_stats") {
    val userId = reference("user_id", Users, onDelete = ReferenceOption.CASCADE)
    val totalScore = long("total_score").default(0L)
    val totalDistanceMeters = double("total_distance_meters").default(0.0)
    val botsCaught = integer("bots_caught").default(0)
    val gamesPlayed = integer("games_played").default(0)
    val updatedAt = timestampWithTimeZone("updated_at")
    override val primaryKey = PrimaryKey(userId)
}

// ---------------------------------------------------------------------------
// Repository boundary
// ---------------------------------------------------------------------------

interface GameRepository {
    suspend fun findActiveSession(userId: Long): GameSession?
    suspend fun findSession(sessionId: Long): GameSession?

    /**
     * Inserts a fresh ACTIVE session. Returns `null` when the user already has an
     * ACTIVE session (partial unique index / service race), so the caller can
     * resume it instead of creating a second one.
     */
    suspend fun createSession(
        userId: Long,
        mode: String,
        now: OffsetDateTime,
        latitude: Double,
        longitude: Double,
    ): GameSession?

    /** Updates the mutable progress fields of an ACTIVE session (never status/result). */
    suspend fun updateSession(session: GameSession)

    suspend fun listActiveBots(sessionId: Long, batch: Int): List<GameBot>
    suspend fun insertBots(bots: List<NewGameBot>): List<GameBot>
    suspend fun updateBots(bots: List<GameBot>)

    /**
     * Atomically marks the session FINISHED, adds its totals to `user_game_stats`
     * exactly once and stores the result snapshot. A repeat call returns the stored
     * result with `alreadyFinished = true` and does not touch stats. Returns `null`
     * when the session does not exist or belongs to another user.
     */
    suspend fun finalizeSession(
        sessionId: Long,
        userId: Long,
        finishedAt: OffsetDateTime,
        finishReason: String,
    ): FinishGameOutcome?

    /** Players with at least one finished game, in leaderboard order. */
    suspend fun listRankedPlayers(): List<GamePlayerStats>
    suspend fun statsFor(userId: Long): GamePlayerStats?
}

class ExposedGameRepository : GameRepository {

    override suspend fun findActiveSession(userId: Long): GameSession? = transaction {
        GameSessionsTable.selectAll()
            .where {
                (GameSessionsTable.userId eq EntityID(userId, Users)) and
                    (GameSessionsTable.status eq GameStatus.ACTIVE)
            }
            .orderBy(GameSessionsTable.startedAt to SortOrder.DESC, GameSessionsTable.id to SortOrder.DESC)
            .limit(1)
            .singleOrNull()
            ?.toSession()
    }

    override suspend fun findSession(sessionId: Long): GameSession? = transaction { loadSession(sessionId) }

    override suspend fun createSession(
        userId: Long,
        mode: String,
        now: OffsetDateTime,
        latitude: Double,
        longitude: Double,
    ): GameSession? = transaction {
        val id = try {
            GameSessionsTable.insertAndGetId {
                it[GameSessionsTable.userId] = EntityID(userId, Users)
                it[GameSessionsTable.mode] = mode
                it[status] = GameStatus.ACTIVE
                it[startedAt] = now
                it[lastLocationAt] = now
                it[lastLat] = latitude
                it[lastLon] = longitude
                it[distanceMeters] = 0.0
                it[botsCaught] = 0
                it[batch] = 1
                it[score] = 0
                it[createdAt] = now
                it[updatedAt] = now
            }.value
        } catch (e: ExposedSQLException) {
            if (e.isUniqueViolation()) return@transaction null else throw e
        }
        loadSession(id)
    }

    override suspend fun updateSession(session: GameSession) {
        transaction {
            GameSessionsTable.update({ GameSessionsTable.id eq EntityID(session.id, GameSessionsTable) }) {
                it[lastLocationAt] = session.lastLocationAt
                it[lastLat] = session.lastLat
                it[lastLon] = session.lastLon
                it[outsideSince] = session.outsideSince
                it[distanceMeters] = session.distanceMeters
                it[botsCaught] = session.botsCaught
                it[batch] = session.batch
                it[score] = session.score
                it[updatedAt] = OffsetDateTime.now(ZoneOffset.UTC)
            }
        }
    }

    override suspend fun listActiveBots(sessionId: Long, batch: Int): List<GameBot> = transaction {
        GameBotsTable.selectAll()
            .where {
                (GameBotsTable.sessionId eq EntityID(sessionId, GameSessionsTable)) and
                    (GameBotsTable.batch eq batch) and
                    GameBotsTable.caughtAt.isNull()
            }
            .orderBy(GameBotsTable.slot to SortOrder.ASC)
            .map { it.toBot() }
    }

    override suspend fun insertBots(bots: List<NewGameBot>): List<GameBot> {
        if (bots.isEmpty()) return emptyList()
        return transaction {
            val now = OffsetDateTime.now(ZoneOffset.UTC)
            bots.map { bot ->
                val id = GameBotsTable.insertAndGetId {
                    it[sessionId] = EntityID(bot.sessionId, GameSessionsTable)
                    it[batch] = bot.batch
                    it[slot] = bot.slot
                    it[name] = bot.name
                    it[color] = bot.color
                    it[speedKmh] = bot.speedKmh
                    it[latitude] = bot.latitude
                    it[longitude] = bot.longitude
                    it[legGeometry] = bot.leg
                    it[legDistanceMeters] = bot.legDistanceMeters
                    it[legStartedAt] = bot.legStartedAt
                    it[pauseUntil] = bot.pauseUntil
                    it[createdAt] = bot.legStartedAt ?: now
                    it[updatedAt] = bot.legStartedAt ?: now
                }.value
                bot.toRecord(id)
            }
        }
    }

    override suspend fun updateBots(bots: List<GameBot>) {
        if (bots.isEmpty()) return
        transaction {
            val now = OffsetDateTime.now(ZoneOffset.UTC)
            bots.forEach { bot ->
                GameBotsTable.update({ GameBotsTable.id eq EntityID(bot.id, GameBotsTable) }) {
                    it[latitude] = bot.latitude
                    it[longitude] = bot.longitude
                    it[legGeometry] = bot.leg
                    it[legDistanceMeters] = bot.legDistanceMeters
                    it[legStartedAt] = bot.legStartedAt
                    it[pauseUntil] = bot.pauseUntil
                    it[caughtAt] = bot.caughtAt
                    it[updatedAt] = now
                }
            }
        }
    }

    override suspend fun finalizeSession(
        sessionId: Long,
        userId: Long,
        finishedAt: OffsetDateTime,
        finishReason: String,
    ): FinishGameOutcome? = transaction {
        val session = GameSessionsTable.selectAll()
            .where {
                (GameSessionsTable.id eq EntityID(sessionId, GameSessionsTable)) and
                    (GameSessionsTable.userId eq EntityID(userId, Users))
            }
            .limit(1)
            .forUpdate()
            .singleOrNull()
            ?.toSession()
            ?: return@transaction null

        if (session.status == GameStatus.FINISHED) {
            val stored = session.result ?: return@transaction null
            return@transaction FinishGameOutcome(stored, alreadyFinished = true)
        }

        val distancePoints = GameScoring.distancePoints(session.distanceMeters)
        val botPoints = GameScoring.botPoints(session.botsCaught)
        val score = GameScoring.score(session.distanceMeters, session.botsCaught)

        GameSessionsTable.update({ GameSessionsTable.id eq EntityID(sessionId, GameSessionsTable) }) {
            it[status] = GameStatus.FINISHED
            it[GameSessionsTable.finishedAt] = finishedAt
            it[GameSessionsTable.finishReason] = finishReason
            it[GameSessionsTable.score] = score
            it[updatedAt] = finishedAt
        }

        val existingStats = UserGameStatsTable.selectAll()
            .where { UserGameStatsTable.userId eq EntityID(userId, Users) }
            .limit(1)
            .forUpdate()
            .singleOrNull()

        val newTotalScore: Long
        val newTotalDistance: Double
        val newBotsCaught: Int
        val newGamesPlayed: Int
        if (existingStats == null) {
            newTotalScore = score.toLong()
            newTotalDistance = session.distanceMeters
            newBotsCaught = session.botsCaught
            newGamesPlayed = 1
            UserGameStatsTable.insert {
                it[UserGameStatsTable.userId] = EntityID(userId, Users)
                it[totalScore] = newTotalScore
                it[totalDistanceMeters] = newTotalDistance
                it[botsCaught] = newBotsCaught
                it[gamesPlayed] = newGamesPlayed
                it[updatedAt] = finishedAt
            }
        } else {
            newTotalScore = existingStats[UserGameStatsTable.totalScore] + score
            newTotalDistance = existingStats[UserGameStatsTable.totalDistanceMeters] + session.distanceMeters
            newBotsCaught = existingStats[UserGameStatsTable.botsCaught] + session.botsCaught
            newGamesPlayed = existingStats[UserGameStatsTable.gamesPlayed] + 1
            UserGameStatsTable.update({ UserGameStatsTable.userId eq EntityID(userId, Users) }) {
                it[totalScore] = newTotalScore
                it[totalDistanceMeters] = newTotalDistance
                it[botsCaught] = newBotsCaught
                it[gamesPlayed] = newGamesPlayed
                it[updatedAt] = finishedAt
            }
        }

        val ranked = rankedPlayers()
        val rank = ranked.indexOfFirst { it.userId == userId }.takeIf { it >= 0 }?.plus(1)
        val result = GameResultDto(
            sessionId = session.id,
            mode = session.mode,
            status = GameStatus.FINISHED,
            startedAt = session.startedAt.toString(),
            finishedAt = finishedAt.toString(),
            distanceMeters = session.distanceMeters,
            botsCaught = session.botsCaught,
            distancePoints = distancePoints,
            botPoints = botPoints,
            score = score,
            totalScore = newTotalScore,
            gamesPlayed = newGamesPlayed,
            botsCaughtTotal = newBotsCaught,
            rank = rank,
            totalPlayers = ranked.size,
            finishReason = finishReason,
        )

        GameSessionsTable.update({ GameSessionsTable.id eq EntityID(sessionId, GameSessionsTable) }) {
            it[resultJson] = result
            it[updatedAt] = finishedAt
        }
        FinishGameOutcome(result, alreadyFinished = false)
    }

    override suspend fun listRankedPlayers(): List<GamePlayerStats> = transaction { rankedPlayers() }

    override suspend fun statsFor(userId: Long): GamePlayerStats? = transaction {
        (UserGameStatsTable innerJoin Users)
            .select(
                UserGameStatsTable.userId,
                Users.username,
                UserGameStatsTable.totalScore,
                UserGameStatsTable.totalDistanceMeters,
                UserGameStatsTable.botsCaught,
                UserGameStatsTable.gamesPlayed,
                UserGameStatsTable.updatedAt,
            )
            .where { UserGameStatsTable.userId eq EntityID(userId, Users) }
            .limit(1)
            .singleOrNull()
            ?.toPlayerStats()
    }

    private fun rankedPlayers(): List<GamePlayerStats> {
        val rows = (UserGameStatsTable innerJoin Users)
            .select(
                UserGameStatsTable.userId,
                Users.username,
                UserGameStatsTable.totalScore,
                UserGameStatsTable.totalDistanceMeters,
                UserGameStatsTable.botsCaught,
                UserGameStatsTable.gamesPlayed,
                UserGameStatsTable.updatedAt,
            )
            .map { it.toPlayerStats() }
        return GameScoring.rankPlayers(rows)
    }

    private fun loadSession(sessionId: Long): GameSession? =
        GameSessionsTable.selectAll()
            .where { GameSessionsTable.id eq EntityID(sessionId, GameSessionsTable) }
            .limit(1)
            .singleOrNull()
            ?.toSession()

    private fun org.jetbrains.exposed.sql.ResultRow.toSession(): GameSession = GameSession(
        id = this[GameSessionsTable.id].value,
        userId = this[GameSessionsTable.userId].value,
        mode = this[GameSessionsTable.mode],
        status = this[GameSessionsTable.status],
        startedAt = this[GameSessionsTable.startedAt],
        finishedAt = this[GameSessionsTable.finishedAt],
        lastLocationAt = this[GameSessionsTable.lastLocationAt],
        lastLat = this[GameSessionsTable.lastLat],
        lastLon = this[GameSessionsTable.lastLon],
        outsideSince = this[GameSessionsTable.outsideSince],
        distanceMeters = this[GameSessionsTable.distanceMeters],
        botsCaught = this[GameSessionsTable.botsCaught],
        batch = this[GameSessionsTable.batch],
        score = this[GameSessionsTable.score],
        finishReason = this[GameSessionsTable.finishReason],
        result = this[GameSessionsTable.resultJson],
    )

    private fun org.jetbrains.exposed.sql.ResultRow.toBot(): GameBot = GameBot(
        id = this[GameBotsTable.id].value,
        sessionId = this[GameBotsTable.sessionId].value,
        batch = this[GameBotsTable.batch],
        slot = this[GameBotsTable.slot],
        name = this[GameBotsTable.name],
        color = this[GameBotsTable.color],
        speedKmh = this[GameBotsTable.speedKmh],
        latitude = this[GameBotsTable.latitude],
        longitude = this[GameBotsTable.longitude],
        leg = this[GameBotsTable.legGeometry],
        legDistanceMeters = this[GameBotsTable.legDistanceMeters],
        legStartedAt = this[GameBotsTable.legStartedAt],
        pauseUntil = this[GameBotsTable.pauseUntil],
        caughtAt = this[GameBotsTable.caughtAt],
    )

    private fun org.jetbrains.exposed.sql.ResultRow.toPlayerStats(): GamePlayerStats = GamePlayerStats(
        userId = this[UserGameStatsTable.userId].value,
        username = this[Users.username],
        totalScore = this[UserGameStatsTable.totalScore],
        totalDistanceMeters = this[UserGameStatsTable.totalDistanceMeters],
        botsCaught = this[UserGameStatsTable.botsCaught],
        gamesPlayed = this[UserGameStatsTable.gamesPlayed],
        updatedAt = this[UserGameStatsTable.updatedAt],
    )

    private fun NewGameBot.toRecord(id: Long): GameBot = GameBot(
        id = id,
        sessionId = sessionId,
        batch = batch,
        slot = slot,
        name = name,
        color = color,
        speedKmh = speedKmh,
        latitude = latitude,
        longitude = longitude,
        leg = leg,
        legDistanceMeters = legDistanceMeters,
        legStartedAt = legStartedAt,
        pauseUntil = pauseUntil,
        caughtAt = null,
    )
}
