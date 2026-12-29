package com.walkingtogether.features.game

import com.walkingtogether.core.http.ApiException
import com.walkingtogether.core.http.NotFoundException
import com.walkingtogether.core.http.ValidationException
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Clock
import java.time.Duration
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

/**
 * "Погоня за монстрами": server-authoritative game sessions.
 *
 * The server owns the score, catches and bot movement. The client only sends its
 * coordinates; distance is the haversine between successive accepted in-city
 * points and catches are evaluated against server-computed bot positions within
 * the 30 m catch radius. No speed/accuracy anti-cheat is applied: any valid
 * in-city coordinates are accepted, however fast they move.
 *
 * A game is not a walk: nothing here touches `walks`/history.
 *
 * Bot movement is deterministic from persisted leg polylines + timestamps, so an
 * ACTIVE session survives backend restarts; each request advances bots from the
 * last stored leg state to the request time. If OSRM is unavailable, legs fall
 * back to straight geodesics so the game still runs.
 */
class GameService(
    private val repository: GameRepository = ExposedGameRepository(),
    private val router: GameRouteRouter = StraightLineGameRouter(),
    private val boundary: CityBoundary = CityBoundary.spb(),
    private val clock: Clock = Clock.systemUTC(),
    private val random: Random = Random.Default,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {

    // -----------------------------------------------------------------------
    // Public API
    // -----------------------------------------------------------------------

    /**
     * Starts a game or resumes the user's ACTIVE session. Resuming returns the
     * existing session (HTTP 200, `created = false`); a fresh session is 201.
     * Only a NEW session is checked against the SPb boundary (an existing active
     * session may be resumed from outside the city so the client can show the
     * outside-city warning).
     */
    suspend fun start(userId: Long, request: StartGameRequest): StartGameOutcome =
        withContext(ioDispatcher) {
            val mode = normalizeMode(request.mode)
            val point = requirePoint(request.latitude, request.longitude)
            val now = now()

            var active = repository.findActiveSession(userId)
            if (active != null) {
                val reason = autoFinishReason(active, now)
                if (reason != null) {
                    repository.finalizeSession(active.id, userId, now, reason)
                    active = null
                }
            }
            if (active != null) {
                val bots = advanceBots(active, now)
                return@withContext StartGameOutcome(
                    state = buildState(active, bots, emptyList()),
                    created = false,
                )
            }

            if (!boundary.contains(point)) throw outsideZone()
            val session = repository.createSession(userId, mode, now, point.lat, point.lon)
            if (session == null) {
                // Lost the race against a concurrent start: resume the winner.
                val existing = repository.findActiveSession(userId)
                    ?: error("Game session could not be created or resumed")
                val bots = advanceBots(existing, now)
                return@withContext StartGameOutcome(
                    state = buildState(existing, bots, emptyList()),
                    created = false,
                )
            }

            val routeCtx = RouteContext(router)
            val newBots = spawnBatch(session, point, batch = session.batch, now = now, routeCtx = routeCtx)
            val bots = repository.insertBots(newBots)
            StartGameOutcome(state = buildState(session, bots, emptyList()), created = true)
        }

    /** Active session for resume, or `null` (stale/outside-finished sessions are auto-finished). */
    suspend fun active(userId: Long): GameStateDto? = withContext(ioDispatcher) {
        val now = now()
        val session = repository.findActiveSession(userId) ?: return@withContext null
        val reason = autoFinishReason(session, now)
        if (reason != null) {
            repository.finalizeSession(session.id, userId, now, reason)
            return@withContext null
        }
        val bots = advanceBots(session, now)
        buildState(session, bots, emptyList())
    }

    /** Polling/resume state: advances bots to now, never adds user distance or catches. */
    suspend fun state(userId: Long, sessionId: Long): GameStateDto = withContext(ioDispatcher) {
        val now = now()
        val session = ownedSession(userId, sessionId)
        if (session.status == GameStatus.FINISHED) return@withContext finishedState(session)
        val autoFinished = autoFinishedOrNull(session, now)
        if (autoFinished != null) return@withContext finishedState(autoFinished)
        val bots = advanceBots(session, now)
        buildState(session, bots, emptyList())
    }

    /**
     * Processes one user location. In-city points add distance and may catch bots;
     * outside-city points add nothing and start the 60 s auto-finish timer.
     */
    suspend fun location(userId: Long, sessionId: Long, request: GameLocationRequest): GameStateDto =
        withContext(ioDispatcher) {
            val point = requirePoint(request.latitude, request.longitude)
            val now = now()
            val session = ownedSession(userId, sessionId)
            if (session.status == GameStatus.FINISHED) return@withContext finishedState(session)
            val autoFinished = autoFinishedOrNull(session, now)
            if (autoFinished != null) return@withContext finishedState(autoFinished)
            applyLocation(session, point, now).state
        }

    /**
     * Finishes the session (USER_FINISHED, or OUTSIDE_CITY if the outside timer
     * already elapsed). Optional coordinates are processed as a final location
     * first. Idempotent: a repeat call returns the stored result and never adds
     * stats twice.
     */
    suspend fun finish(userId: Long, sessionId: Long, request: FinishGameRequest): GameResultDto =
        withContext(ioDispatcher) {
            val now = now()
            val session = ownedSession(userId, sessionId)
            if (session.status == GameStatus.FINISHED) return@withContext storedResult(session)

            val autoReason = autoFinishReason(session, now)
            if (autoReason != null) {
                val outcome = repository.finalizeSession(session.id, userId, now, autoReason)
                    ?: throw sessionNotFound()
                return@withContext outcome.result
            }

            if ((request.latitude == null) != (request.longitude == null)) {
                throw ValidationException("Укажите и широту, и долготу")
            }
            var current = session
            if (request.latitude != null && request.longitude != null) {
                val point = requirePoint(request.latitude, request.longitude)
                val outcome = applyLocation(current, point, now)
                if (outcome.finished) {
                    val result = outcome.result ?: repository.findSession(sessionId)?.result
                    if (result != null) return@withContext result
                }
                current = repository.findSession(sessionId) ?: current
            }

            val outcome = repository.finalizeSession(
                sessionId = current.id,
                userId = userId,
                finishedAt = now,
                finishReason = GameFinishReason.USER_FINISHED,
            ) ?: throw sessionNotFound()
            outcome.result
        }

    suspend fun profile(userId: Long): GameProfileDto = withContext(ioDispatcher) {
        val ranked = GameScoring.rankPlayers(repository.listRankedPlayers())
        val stats = repository.statsFor(userId)?.takeIf { it.gamesPlayed > 0 }
        GameProfileDto(
            totalScore = stats?.totalScore ?: 0L,
            totalDistanceMeters = stats?.totalDistanceMeters ?: 0.0,
            botsCaught = stats?.botsCaught ?: 0,
            gamesPlayed = stats?.gamesPlayed ?: 0,
            rank = ranked.indexOfFirst { it.userId == userId }.takeIf { it >= 0 }?.plus(1),
            totalPlayers = ranked.size,
        )
    }

    suspend fun leaderboard(userId: Long, limit: Int): GameLeaderboardDto = withContext(ioDispatcher) {
        val safeLimit = limit.coerceIn(1, MAX_LEADERBOARD_LIMIT)
        val ranked = GameScoring.rankPlayers(repository.listRankedPlayers())
        val entries = ranked.mapIndexed { index, player ->
            GameScoring.leaderboardEntry(rank = index + 1, player = player)
        }
        GameLeaderboardDto(
            items = entries.take(safeLimit),
            me = entries.firstOrNull { it.userId == userId },
            totalPlayers = entries.size,
        )
    }

    // -----------------------------------------------------------------------
    // Location processing
    // -----------------------------------------------------------------------

    private data class LocationOutcome(
        val state: GameStateDto,
        val finished: Boolean,
        val result: GameResultDto? = null,
    )

    private suspend fun applyLocation(
        session: GameSession,
        point: GeoPoint,
        now: OffsetDateTime,
    ): LocationOutcome {
        val routeCtx = RouteContext(router)
        val inCity = boundary.contains(point)
        // In-city submissions are the user's current position for the bot leash
        // (immediate respawn/bias on a long jump); outside points do not move the
        // user cursor, so bots keep using the last accepted in-city point.
        val activeBots = advanceBots(
            session = session,
            now = now,
            routeCtx = routeCtx,
            userPointOverride = if (inCity) point else null,
        ).toMutableList()

        if (!inCity) {
            // No distance, no catches while outside; start/continue the 60 s timer.
            val outsideSince = session.outsideSince ?: now
            val updated = session.copy(
                outsideSince = outsideSince,
                lastLocationAt = now,
                score = GameScoring.score(session.distanceMeters, session.botsCaught),
            )
            val outsideMillis = Duration.between(outsideSince, now).toMillis()
            if (outsideMillis >= GameRules.OUTSIDE_CITY_FINISH_SECONDS * 1000L) {
                repository.updateSession(updated)
                val outcome = repository.finalizeSession(
                    updated.id,
                    updated.userId,
                    now,
                    GameFinishReason.OUTSIDE_CITY,
                )
                val finished = repository.findSession(updated.id) ?: updated.copy(
                    status = GameStatus.FINISHED,
                    finishedAt = now,
                    finishReason = GameFinishReason.OUTSIDE_CITY,
                )
                return LocationOutcome(
                    state = finishedState(finished),
                    finished = true,
                    result = outcome?.result,
                )
            }
            repository.updateSession(updated)
            return LocationOutcome(
                state = buildState(updated, activeBots, emptyList()),
                finished = false,
            )
        }

        // In-city: distance from the previous accepted in-city point (outside
        // submissions never move the cursor and never add distance).
        val previous = userPoint(session)
        val added = if (previous != null) GeoMath.haversineMeters(previous, point) else 0.0
        val distance = session.distanceMeters + added

        var botsCaught = session.botsCaught
        val events = mutableListOf<GameEventDto>()
        val remaining = mutableListOf<GameBot>()
        val caughtNow = mutableListOf<GameBot>()
        val currentBatch = session.batch
        for (bot in activeBots) {
            val botPoint = GeoPoint(bot.latitude, bot.longitude)
            if (GeoMath.haversineMeters(botPoint, point) <= GameRules.CATCH_RADIUS_METERS) {
                caughtNow += bot.copy(caughtAt = now)
                botsCaught += 1
                events += GameEventDto(
                    type = GameEventType.BOT_CAUGHT,
                    botId = bot.id,
                    botName = bot.name,
                    points = GameRules.BOT_POINTS,
                    batch = currentBatch,
                )
            } else {
                remaining += bot
            }
        }
        if (caughtNow.isNotEmpty()) repository.updateBots(caughtNow)

        var batch = currentBatch
        var nextBots: List<GameBot> = remaining
        if (activeBots.isNotEmpty() && remaining.isEmpty()) {
            // Every bot of the current batch is caught: immediately spawn the next one.
            batch = currentBatch + 1
            val batchSession = session.copy(batch = batch)
            nextBots = repository.insertBots(
                spawnBatch(batchSession, point, batch = batch, now = now, routeCtx = routeCtx),
            )
            events += GameEventDto(type = GameEventType.NEW_BATCH, batch = batch)
        }

        val updated = session.copy(
            lastLat = point.lat,
            lastLon = point.lon,
            lastLocationAt = now,
            outsideSince = null,
            distanceMeters = distance,
            botsCaught = botsCaught,
            batch = batch,
            score = GameScoring.score(distance, botsCaught),
        )
        repository.updateSession(updated)
        return LocationOutcome(
            state = buildState(updated, nextBots, events),
            finished = false,
        )
    }

    // -----------------------------------------------------------------------
    // Bot simulation
    // -----------------------------------------------------------------------

    /** Advances every active bot to [now] and persists the new positions/legs. */
    private suspend fun advanceBots(
        session: GameSession,
        now: OffsetDateTime,
        routeCtx: RouteContext = RouteContext(router),
        userPointOverride: GeoPoint? = null,
    ): List<GameBot> {
        val active = repository.listActiveBots(session.id, session.batch).toMutableList()
        if (active.isEmpty()) return active
        val userPoint = userPointOverride ?: userPoint(session)
        var changed = false

        for (index in active.indices) {
            var bot = active[index]
            var guard = 0
            var settled = false
            while (guard < GameRules.MAX_SIMULATED_LEGS) {
                guard++
                val leg = bot.leg
                val legStartedAt = bot.legStartedAt
                val pauseUntil = bot.pauseUntil
                if (leg == null || leg.points.size < 2 || legStartedAt == null || pauseUntil == null) {
                    // Defensive: a bot row without a valid plan gets a fresh leg from its position.
                    val base = GeoPoint(bot.latitude, bot.longitude)
                    val plan = planLeg(
                        from = base,
                        userPoint = userPoint ?: base,
                        speedKmh = bot.speedKmh,
                        legStart = now,
                        previousLeg = null,
                        routeCtx = routeCtx,
                        forceTowardUser = false,
                    )
                    bot = bot.withLeg(base, plan, now)
                    changed = true
                    continue
                }

                // Long gap (app suspended / no requests for a while): don't replay
                // dozens of OSRM legs in one request. Fast-forward to the end of
                // the stored leg and plan a fresh one from now (respawning if the
                // user got >1 km away).
                if (Duration.between(pauseUntil, now).toMillis() >= CATCH_UP_GAP_MILLIS) {
                    val base = leg.points.lastOrNull() ?: GeoPoint(bot.latitude, bot.longitude)
                    val distanceToUser = userPoint?.let { GeoMath.haversineMeters(base, it) }
                    bot = if (
                        userPoint != null &&
                        distanceToUser != null &&
                        distanceToUser > GameRules.LEASH_RESPAWN_METERS
                    ) {
                        respawn(bot, userPoint, now, routeCtx)
                    } else {
                        val plan = planLeg(
                            from = base,
                            userPoint = userPoint ?: base,
                            speedKmh = bot.speedKmh,
                            legStart = now,
                            previousLeg = null,
                            routeCtx = routeCtx,
                            forceTowardUser = (distanceToUser ?: 0.0) > GameRules.LEASH_BIAS_METERS,
                        )
                        bot.withLeg(base, plan, now)
                    }
                    changed = true
                    continue
                }

                if (now.isBefore(pauseUntil)) {
                    val position = botPositionAt(bot, now)
                    if (
                        userPoint != null &&
                        GeoMath.haversineMeters(position, userPoint) > GameRules.LEASH_RESPAWN_METERS
                    ) {
                        bot = respawn(bot, userPoint, now, routeCtx)
                        changed = true
                        continue
                    }
                    if (position.lat != bot.latitude || position.lon != bot.longitude) {
                        bot = bot.copy(latitude = position.lat, longitude = position.lon)
                        changed = true
                    }
                    settled = true
                    break
                }

                // The leg and its pause are over: the next leg starts at pauseUntil so
                // catch-up after a gap stays time-accurate (pause included).
                val legStart = pauseUntil
                val legEnd = leg.points.last()
                val distanceToUser = userPoint?.let { GeoMath.haversineMeters(legEnd, it) }
                if (userPoint != null && distanceToUser != null && distanceToUser > GameRules.LEASH_RESPAWN_METERS) {
                    bot = respawn(bot, userPoint, legStart, routeCtx)
                    changed = true
                    continue
                }
                val plan = planLeg(
                    from = legEnd,
                    userPoint = userPoint ?: legEnd,
                    speedKmh = bot.speedKmh,
                    legStart = legStart,
                    previousLeg = leg,
                    routeCtx = routeCtx,
                    forceTowardUser = (distanceToUser ?: 0.0) > GameRules.LEASH_BIAS_METERS,
                )
                bot = bot.withLeg(legEnd, plan, legStart)
                changed = true
            }
            if (!settled) {
                // Long catch-up: jump to the current leg end and restart from now rather
                // than replaying an unbounded number of OSRM legs in one request.
                val base = bot.leg?.points?.lastOrNull() ?: GeoPoint(bot.latitude, bot.longitude)
                val plan = planLeg(
                    from = base,
                    userPoint = userPoint ?: base,
                    speedKmh = bot.speedKmh,
                    legStart = now,
                    previousLeg = null,
                    routeCtx = routeCtx,
                    forceTowardUser = false,
                )
                bot = bot.withLeg(base, plan, now)
                changed = true
            }
            active[index] = bot
        }

        if (changed) repository.updateBots(active)
        return active.filter { it.caughtAt == null }
    }

    /** Position along the current leg at [now]; pauses hold the leg's end point. */
    private fun botPositionAt(bot: GameBot, now: OffsetDateTime): GeoPoint {
        val leg = bot.leg ?: return GeoPoint(bot.latitude, bot.longitude)
        val startedAt = bot.legStartedAt ?: return leg.points.firstOrNull() ?: GeoPoint(bot.latitude, bot.longitude)
        val elapsedSeconds = Duration.between(startedAt, now).toMillis().coerceAtLeast(0L) / 1000.0
        val speedMetersPerSecond = bot.speedKmh / 3.6
        val distance = (elapsedSeconds * speedMetersPerSecond).coerceAtMost(bot.legDistanceMeters)
        return GeoMath.interpolateAlong(leg.points, distance)
    }

    private suspend fun respawn(
        bot: GameBot,
        userPoint: GeoPoint,
        at: OffsetDateTime,
        routeCtx: RouteContext,
    ): GameBot {
        val spawn = chooseSpawnPoint(userPoint, emptyList(), routeCtx)
        val plan = planLeg(
            from = spawn,
            userPoint = userPoint,
            speedKmh = bot.speedKmh,
            legStart = at,
            previousLeg = null,
            routeCtx = routeCtx,
            forceTowardUser = false,
        )
        return bot.withLeg(spawn, plan, at)
    }

    private fun GameBot.withLeg(base: GeoPoint, plan: LegPlan, at: OffsetDateTime): GameBot = copy(
        latitude = base.lat,
        longitude = base.lon,
        leg = plan.path,
        legDistanceMeters = plan.distanceMeters,
        legStartedAt = at,
        pauseUntil = plan.pauseUntil,
    )

    /**
     * Spawns one full batch around [userPoint] (150–450 m road distance from the
     * user, inside SPb, at least 40 m apart) with the fixed names/colors. Speeds
     * are random within the mode range and stay per-bot for the whole session.
     */
    private suspend fun spawnBatch(
        session: GameSession,
        userPoint: GeoPoint,
        batch: Int,
        now: OffsetDateTime,
        routeCtx: RouteContext,
    ): List<NewGameBot> {
        val bots = mutableListOf<NewGameBot>()
        val spawnPoints = mutableListOf<GeoPoint>()
        for (slot in 0 until GameRules.BOTS_PER_BATCH) {
            val speed = randomSpeedKmh(session.mode)
            val spawn = chooseSpawnPoint(userPoint, spawnPoints, routeCtx)
            val plan = planLeg(
                from = spawn,
                userPoint = userPoint,
                speedKmh = speed,
                legStart = now,
                previousLeg = null,
                routeCtx = routeCtx,
                forceTowardUser = false,
            )
            spawnPoints += spawn
            bots += NewGameBot(
                sessionId = session.id,
                batch = batch,
                slot = slot,
                name = GameRules.BOT_NAMES[slot],
                color = GameRules.BOT_COLORS[slot],
                speedKmh = speed,
                latitude = spawn.lat,
                longitude = spawn.lon,
                leg = plan.path,
                legDistanceMeters = plan.distanceMeters,
                legStartedAt = now,
                pauseUntil = plan.pauseUntil,
            )
        }
        return bots
    }

    private fun randomSpeedKmh(mode: String): Double {
        val range = GameRules.speedRangeKmh(mode)
        return random.nextDouble(range.start, range.endInclusive)
    }

    /**
     * Random SPb spawn point at 150–450 m **road** distance from the user. Uses
     * the router to validate the road distance; falls back to a deterministic
     * bearing scan (and finally the closest in-city candidate) near the boundary.
     */
    private suspend fun chooseSpawnPoint(
        userPoint: GeoPoint,
        existing: List<GeoPoint>,
        routeCtx: RouteContext,
    ): GeoPoint {
        var roadDistanceFallback: GeoPoint? = null
        var separationFallback: GeoPoint? = null

        repeat(GameRules.SPAWN_ATTEMPTS) {
            val bearing = random.nextDouble(0.0, 360.0)
            val distance = random.nextDouble(GameRules.SPAWN_MIN_METERS, GameRules.SPAWN_MAX_METERS)
            val candidate = GeoMath.destination(userPoint, bearing, distance)
            if (!boundary.contains(candidate)) return@repeat
            val route = routeCtx.route(userPoint, candidate)
            if (route.distanceMeters !in GameRules.SPAWN_MIN_METERS..GameRules.SPAWN_MAX_METERS) {
                if (roadDistanceFallback == null) roadDistanceFallback = candidate
                return@repeat
            }
            if (existing.any { GeoMath.haversineMeters(it, candidate) < GameRules.MIN_SPAWN_SEPARATION_METERS }) {
                if (separationFallback == null) separationFallback = candidate
                return@repeat
            }
            return candidate
        }

        // Deterministic scan for tight spots / failed random attempts.
        for (distance in listOf(300.0, 400.0, 250.0, 450.0, 200.0, 150.0)) {
            for (step in 0 until 36) {
                val candidate = GeoMath.destination(userPoint, step * 10.0, distance)
                if (!boundary.contains(candidate)) continue
                val route = routeCtx.route(userPoint, candidate)
                if (route.distanceMeters in GameRules.SPAWN_MIN_METERS..GameRules.SPAWN_MAX_METERS) {
                    if (existing.any { GeoMath.haversineMeters(it, candidate) < GameRules.MIN_SPAWN_SEPARATION_METERS }) {
                        if (separationFallback == null) separationFallback = candidate
                        continue
                    }
                    return candidate
                }
                if (roadDistanceFallback == null) roadDistanceFallback = candidate
            }
        }
        return separationFallback ?: roadDistanceFallback ?: userPoint
    }

    private data class LegPlan(
        val path: BotLegPath,
        val distanceMeters: Double,
        val pauseUntil: OffsetDateTime,
    )

    /**
     * Plans the next 200–500 m road leg from [from]. Away from the user it picks a
     * random road target and avoids an immediate U-turn (the bearing must not be
     * close to the reverse of the previous leg); when the bot is >600 m from the
     * user (or the leash forces it) the target is biased toward the user.
     */
    private suspend fun planLeg(
        from: GeoPoint,
        userPoint: GeoPoint,
        speedKmh: Double,
        legStart: OffsetDateTime,
        previousLeg: BotLegPath?,
        routeCtx: RouteContext,
        forceTowardUser: Boolean,
    ): LegPlan {
        val distanceToUser = GeoMath.haversineMeters(from, userPoint)
        val towardUser = forceTowardUser || distanceToUser > GameRules.LEASH_BIAS_METERS
        val previousTravelBearing = previousLeg
            ?.takeIf { it.points.size >= 2 }
            ?.let { GeoMath.bearingDegrees(it.points.first(), it.points.last()) }

        var fallback: Pair<GeoPoint, GameRoute>? = null
        for (attempt in 0 until GameRules.LEG_ATTEMPTS) {
            val target = if (towardUser) {
                towardUserTarget(from, userPoint, distanceToUser)
            } else {
                randomLegTarget(from, previousTravelBearing)
            } ?: continue
            val route = routeCtx.route(from, target)
            if (route.distanceMeters in GameRules.LEG_MIN_METERS..GameRules.LEG_MAX_METERS) {
                return buildLegPlan(from, target, route, speedKmh, legStart)
            }
            if (fallback == null) fallback = target to route
        }

        for (distance in listOf(300.0, 250.0, 350.0, 200.0, 450.0)) {
            for (step in 0 until 36) {
                val bearing = step * 10.0
                if (!towardUser && previousTravelBearing != null && isNearUTurn(bearing, previousTravelBearing)) {
                    continue
                }
                val candidate = GeoMath.destination(from, bearing, distance)
                if (!boundary.contains(candidate)) continue
                val route = routeCtx.route(from, candidate)
                if (route.distanceMeters in GameRules.LEG_MIN_METERS..GameRules.LEG_MAX_METERS) {
                    return buildLegPlan(from, candidate, route, speedKmh, legStart)
                }
                if (fallback == null) fallback = candidate to route
            }
        }

        val resolved = fallback ?: run {
            val bearing = if (towardUser) {
                GeoMath.bearingDegrees(from, userPoint)
            } else {
                random.nextDouble(0.0, 360.0)
            }
            val target = GeoMath.destination(from, bearing, GameRules.LEG_MIN_METERS)
            target to routeCtx.route(from, target)
        }
        return buildLegPlan(from, resolved.first, resolved.second, speedKmh, legStart)
    }

    private fun randomLegTarget(from: GeoPoint, previousTravelBearing: Double?): GeoPoint? {
        var fallback: GeoPoint? = null
        repeat(12) {
            val bearing = random.nextDouble(0.0, 360.0)
            val candidate = GeoMath.destination(
                from,
                bearing,
                random.nextDouble(GameRules.LEG_MIN_METERS, GameRules.LEG_MAX_METERS),
            )
            if (!boundary.contains(candidate)) return@repeat
            if (previousTravelBearing != null && isNearUTurn(bearing, previousTravelBearing)) {
                if (fallback == null) fallback = candidate
                return@repeat
            }
            return candidate
        }
        return fallback
    }

    private fun towardUserTarget(from: GeoPoint, userPoint: GeoPoint, distanceToUser: Double): GeoPoint? {
        val bearingToUser = GeoMath.bearingDegrees(from, userPoint)
        val upper = max(
            GameRules.LEG_MIN_METERS + 1.0,
            min(GameRules.LEG_MAX_METERS, distanceToUser),
        )
        repeat(10) {
            val bearing = GeoMath.normalizeBearing(bearingToUser + random.nextDouble(-30.0, 30.0))
            val candidate = GeoMath.destination(
                from,
                bearing,
                random.nextDouble(GameRules.LEG_MIN_METERS, upper),
            )
            if (boundary.contains(candidate)) return candidate
        }
        return null
    }

    private fun isNearUTurn(candidateBearing: Double, previousTravelBearing: Double): Boolean {
        val reverse = GeoMath.normalizeBearing(previousTravelBearing + 180.0)
        return GeoMath.angularDifference(candidateBearing, reverse) < 100.0
    }

    private fun buildLegPlan(
        from: GeoPoint,
        target: GeoPoint,
        route: GameRoute,
        speedKmh: Double,
        legStart: OffsetDateTime,
    ): LegPlan {
        // Always start at the bot's current position and end at the chosen target;
        // intermediate points follow the OSRM polyline.
        val points = buildList {
            add(from)
            for (point in route.points) {
                if (GeoMath.haversineMeters(last(), point) > 0.5) add(point)
            }
            if (GeoMath.haversineMeters(last(), target) > 0.5) add(target)
            if (size < 2) add(target)
        }
        val path = BotLegPath(points)
        val distanceMeters = max(GeoMath.polylineLengthMeters(points), 0.5)
        val speedMetersPerSecond = (speedKmh / 3.6).coerceAtLeast(0.1)
        val travelMillis = ((distanceMeters / speedMetersPerSecond) * 1000.0).toLong().coerceAtLeast(1L)
        val pauseSeconds = random.nextDouble(
            GameRules.TURN_PAUSE_MIN_SECONDS,
            GameRules.TURN_PAUSE_MAX_SECONDS,
        )
        val pauseMillis = (pauseSeconds * 1000.0).toLong().coerceAtLeast(1L)
        val pauseUntil = legStart.plusNanos((travelMillis + pauseMillis) * 1_000_000L)
        return LegPlan(path = path, distanceMeters = distanceMeters, pauseUntil = pauseUntil)
    }

    /**
     * Runs router calls for one request. After the first OSRM failure the rest of
     * the request uses straight-line legs, so an outage costs one timeout, not one
     * per bot leg.
     */
    private class RouteContext(private val router: GameRouteRouter) {
        private var routingFailed = false

        suspend fun route(from: GeoPoint, to: GeoPoint): GameRoute {
            if (!routingFailed) {
                val routed = try {
                    router.route(from, to)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                if (routed != null && routed.points.size >= 2) {
                    val distance = if (routed.distanceMeters.isFinite() && routed.distanceMeters > 0.0) {
                        routed.distanceMeters
                    } else {
                        GeoMath.polylineLengthMeters(routed.points)
                    }
                    return GameRoute(routed.points, distance, routed.durationSeconds)
                }
                routingFailed = true
            }
            return straightRoute(from, to)
        }

        private fun straightRoute(from: GeoPoint, to: GeoPoint): GameRoute {
            val distance = GeoMath.haversineMeters(from, to)
            return GameRoute(points = listOf(from, to), distanceMeters = max(distance, 0.05))
        }
    }

    // -----------------------------------------------------------------------
    // Session/staleness helpers
    // -----------------------------------------------------------------------

    private suspend fun ownedSession(userId: Long, sessionId: Long): GameSession {
        val session = repository.findSession(sessionId) ?: throw sessionNotFound()
        if (session.userId != userId) throw sessionNotFound()
        return session
    }

    /**
     * Auto-finish condition: outside the city continuously for 60 s -> OUTSIDE_CITY;
     * no location updates for 6 h -> USER_FINISHED (the only other contract reason).
     */
    private fun autoFinishReason(session: GameSession, now: OffsetDateTime): String? {
        if (session.status != GameStatus.ACTIVE) return null
        val outsideSince = session.outsideSince
        if (
            outsideSince != null &&
            Duration.between(outsideSince, now).toMillis() >= GameRules.OUTSIDE_CITY_FINISH_SECONDS * 1000L
        ) {
            return GameFinishReason.OUTSIDE_CITY
        }
        val lastActivity = session.lastLocationAt ?: session.startedAt
        if (Duration.between(lastActivity, now).toMillis() >= GameRules.ACTIVE_STALE_SECONDS * 1000L) {
            return GameFinishReason.USER_FINISHED
        }
        return null
    }

    private suspend fun autoFinishedOrNull(session: GameSession, now: OffsetDateTime): GameSession? {
        if (session.status != GameStatus.ACTIVE) return null
        val reason = autoFinishReason(session, now) ?: return null
        repository.finalizeSession(session.id, session.userId, now, reason)
        return repository.findSession(session.id)
    }

    private suspend fun finishedState(session: GameSession): GameStateDto {
        val bots = repository.listActiveBots(session.id, session.batch)
        return buildState(session, bots, emptyList())
    }

    private fun storedResult(session: GameSession): GameResultDto =
        session.result ?: throw sessionNotFound()

    private fun buildState(
        session: GameSession,
        bots: List<GameBot>,
        events: List<GameEventDto>,
    ): GameStateDto = GameStateDto(
        sessionId = session.id,
        mode = session.mode,
        status = session.status,
        startedAt = session.startedAt.toString(),
        finishedAt = session.finishedAt?.toString(),
        batch = session.batch,
        distanceMeters = session.distanceMeters,
        botsCaught = session.botsCaught,
        score = GameScoring.score(session.distanceMeters, session.botsCaught),
        catchRadiusMeters = GameRules.CATCH_RADIUS_METERS,
        outsideCity = session.outsideSince != null ||
            session.finishReason == GameFinishReason.OUTSIDE_CITY,
        bots = bots
            .filter { it.caughtAt == null && it.batch == session.batch }
            .sortedBy { it.slot }
            .map { bot ->
                GameBotDto(
                    id = bot.id,
                    name = bot.name,
                    color = bot.color,
                    latitude = bot.latitude,
                    longitude = bot.longitude,
                    speedKmh = bot.speedKmh,
                )
            },
        events = events,
    )

    private fun userPoint(session: GameSession): GeoPoint? {
        val lat = session.lastLat ?: return null
        val lon = session.lastLon ?: return null
        return GeoPoint(lat, lon)
    }

    private fun normalizeMode(raw: String): String {
        val mode = raw.trim().uppercase()
        if (mode !in GameMode.ALL) throw ValidationException("Режим должен быть WALK или BIKE")
        return mode
    }

    private fun requirePoint(latitude: Double?, longitude: Double?): GeoPoint {
        if (latitude == null || longitude == null) throw ValidationException("Укажите широту и долготу")
        if (!latitude.isFinite() || !longitude.isFinite() || latitude !in -90.0..90.0 || longitude !in -180.0..180.0) {
            throw ValidationException("Некорректные координаты")
        }
        return GeoPoint(latitude, longitude)
    }

    private fun now(): OffsetDateTime = OffsetDateTime.now(clock.withZone(ZoneOffset.UTC))

    private fun outsideZone() = ApiException(
        HttpStatusCode.BadRequest,
        "outside_game_zone",
        "Игра доступна только в Санкт-Петербурге",
    )

    private fun sessionNotFound() = NotFoundException("Игровая сессия не найдена")

    private companion object {
        const val MAX_LEADERBOARD_LIMIT = 100
        const val CATCH_UP_GAP_MILLIS = 300_000L
    }
}
