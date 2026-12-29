package com.walkingtogether.features.game

import java.time.OffsetDateTime

/**
 * In-memory [GameRepository] mirroring the PostgreSQL semantics: one ACTIVE
 * session per user, JSONB leg data kept as objects, atomic finalize with an
 * immutable result snapshot and exactly-once stats accumulation.
 */
class InMemoryGameRepository(
    usernames: Map<Long, String> = emptyMap(),
) : GameRepository {

    private val usernames = usernames.toMutableMap()
    private val sessions = linkedMapOf<Long, GameSession>()
    private val bots = linkedMapOf<Long, GameBot>()
    private val stats = linkedMapOf<Long, GamePlayerStats>()
    private var nextSessionId = 1L
    private var nextBotId = 1L

    override suspend fun findActiveSession(userId: Long): GameSession? =
        sessions.values
            .filter { it.userId == userId && it.status == GameStatus.ACTIVE }
            .sortedWith(compareByDescending<GameSession> { it.startedAt }.thenByDescending { it.id })
            .firstOrNull()

    override suspend fun findSession(sessionId: Long): GameSession? = sessions[sessionId]

    override suspend fun createSession(
        userId: Long,
        mode: String,
        now: OffsetDateTime,
        latitude: Double,
        longitude: Double,
    ): GameSession? {
        if (sessions.values.any { it.userId == userId && it.status == GameStatus.ACTIVE }) return null
        val session = GameSession(
            id = nextSessionId++,
            userId = userId,
            mode = mode,
            status = GameStatus.ACTIVE,
            startedAt = now,
            lastLocationAt = now,
            lastLat = latitude,
            lastLon = longitude,
            distanceMeters = 0.0,
            botsCaught = 0,
            batch = 1,
            score = 0,
        )
        sessions[session.id] = session
        return session
    }

    override suspend fun updateSession(session: GameSession) {
        val existing = sessions[session.id] ?: return
        sessions[session.id] = existing.copy(
            lastLocationAt = session.lastLocationAt,
            lastLat = session.lastLat,
            lastLon = session.lastLon,
            outsideSince = session.outsideSince,
            distanceMeters = session.distanceMeters,
            botsCaught = session.botsCaught,
            batch = session.batch,
            score = session.score,
        )
    }

    override suspend fun listActiveBots(sessionId: Long, batch: Int): List<GameBot> =
        bots.values
            .filter { it.sessionId == sessionId && it.batch == batch && it.caughtAt == null }
            .sortedBy { it.slot }

    override suspend fun insertBots(bots: List<NewGameBot>): List<GameBot> =
        bots.map { newBot ->
            val record = GameBot(
                id = nextBotId++,
                sessionId = newBot.sessionId,
                batch = newBot.batch,
                slot = newBot.slot,
                name = newBot.name,
                color = newBot.color,
                speedKmh = newBot.speedKmh,
                latitude = newBot.latitude,
                longitude = newBot.longitude,
                leg = newBot.leg,
                legDistanceMeters = newBot.legDistanceMeters,
                legStartedAt = newBot.legStartedAt,
                pauseUntil = newBot.pauseUntil,
                caughtAt = null,
            )
            this.bots[record.id] = record
            record
        }

    override suspend fun updateBots(bots: List<GameBot>) {
        bots.forEach { bot -> this.bots[bot.id] = bot }
    }

    override suspend fun finalizeSession(
        sessionId: Long,
        userId: Long,
        finishedAt: OffsetDateTime,
        finishReason: String,
    ): FinishGameOutcome? {
        val session = sessions[sessionId] ?: return null
        if (session.userId != userId) return null
        if (session.status == GameStatus.FINISHED) {
            val stored = session.result ?: return null
            return FinishGameOutcome(stored, alreadyFinished = true)
        }

        val distancePoints = GameScoring.distancePoints(session.distanceMeters)
        val botPoints = GameScoring.botPoints(session.botsCaught)
        val score = GameScoring.score(session.distanceMeters, session.botsCaught)

        val existing = stats[userId]
        val totalScore = (existing?.totalScore ?: 0L) + score
        val totalDistance = (existing?.totalDistanceMeters ?: 0.0) + session.distanceMeters
        val totalBots = (existing?.botsCaught ?: 0) + session.botsCaught
        val gamesPlayed = (existing?.gamesPlayed ?: 0) + 1
        val updatedStats = GamePlayerStats(
            userId = userId,
            username = usernames[userId] ?: "user$userId",
            totalScore = totalScore,
            totalDistanceMeters = totalDistance,
            botsCaught = totalBots,
            gamesPlayed = gamesPlayed,
            updatedAt = finishedAt,
        )
        stats[userId] = updatedStats

        val ranked = GameScoring.rankPlayers(stats.values.toList())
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
            totalScore = totalScore,
            gamesPlayed = gamesPlayed,
            botsCaughtTotal = totalBots,
            rank = rank,
            totalPlayers = ranked.size,
            finishReason = finishReason,
        )
        sessions[sessionId] = session.copy(
            status = GameStatus.FINISHED,
            finishedAt = finishedAt,
            finishReason = finishReason,
            score = score,
            result = result,
        )
        return FinishGameOutcome(result, alreadyFinished = false)
    }

    override suspend fun listRankedPlayers(): List<GamePlayerStats> =
        GameScoring.rankPlayers(stats.values.toList())

    override suspend fun statsFor(userId: Long): GamePlayerStats? = stats[userId]

    // -----------------------------------------------------------------------
    // Test helpers
    // -----------------------------------------------------------------------

    fun seedStats(
        userId: Long,
        username: String,
        totalScore: Long,
        totalDistanceMeters: Double = 0.0,
        botsCaught: Int = 0,
        gamesPlayed: Int = 1,
        updatedAt: OffsetDateTime,
    ) {
        usernames[userId] = username
        stats[userId] = GamePlayerStats(
            userId = userId,
            username = username,
            totalScore = totalScore,
            totalDistanceMeters = totalDistanceMeters,
            botsCaught = botsCaught,
            gamesPlayed = gamesPlayed,
            updatedAt = updatedAt,
        )
    }

    fun sessions(): List<GameSession> = sessions.values.toList()

    fun botsFor(sessionId: Long): List<GameBot> =
        bots.values.filter { it.sessionId == sessionId }.sortedWith(compareBy({ it.batch }, { it.slot }))

    fun statsOf(userId: Long): GamePlayerStats? = stats[userId]
}
