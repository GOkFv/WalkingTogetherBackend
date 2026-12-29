package com.walkingtogether.features.integration

import com.walkingtogether.features.events.EventJoinResult
import com.walkingtogether.features.events.ExposedEventRepository
import com.walkingtogether.features.events.ValidatedEvent
import com.walkingtogether.features.game.BotLegPath
import com.walkingtogether.features.game.ExposedGameRepository
import com.walkingtogether.features.game.GeoPoint
import com.walkingtogether.features.game.NewGameBot
import com.walkingtogether.features.media.ExposedMediaRepository
import com.walkingtogether.features.media.NewMedia
import com.walkingtogether.features.messages.ExposedDirectMessageRepository
import com.walkingtogether.features.notifications.ExposedServerNotificationRepository
import com.walkingtogether.features.notifications.NewServerNotification
import com.walkingtogether.features.notifications.NotificationType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.flywaydb.core.Flyway
import org.junit.Assume.assumeTrue
import org.jetbrains.exposed.sql.Database
import java.sql.DriverManager
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Runs against a real PostgreSQL only when POSTGRES_TEST_DB_URL is set
 * (the postgres-integration job in backend-ci.yml does that). Unit-test runs
 * without a database skip this class.
 */
class PostgresIntegrationTest {

    @Test
    fun `all flyway migrations apply on empty postgres and key tables exist`() {
        val url = System.getenv("POSTGRES_TEST_DB_URL")?.trim().orEmpty()
        assumeTrue("POSTGRES_TEST_DB_URL is not set — skipping PostgreSQL integration test", url.isNotEmpty())
        val user = System.getenv("POSTGRES_TEST_DB_USER")?.trim().orEmpty()
        val password = System.getenv("POSTGRES_TEST_DB_PASSWORD").orEmpty()

        val flyway = Flyway.configure()
            .dataSource(url, user, password)
            .locations("classpath:db/migration")
            .load()
        flyway.migrate()
        // A second migrate must be a no-op and must not fail.
        flyway.migrate()

        DriverManager.getConnection(url, user, password).use { connection ->
            connection.createStatement().use { st ->
                st.executeQuery(
                    "SELECT table_name FROM information_schema.tables WHERE table_schema = 'public'"
                ).use { rs ->
                    val tables = mutableSetOf<String>()
                    while (rs.next()) tables += rs.getString(1)
                    val required = setOf(
                        "users", "routes", "route_points", "walks", "walk_track_points",
                        "walk_participants", "chat_messages", "chat_reads", "user_media",
                        "user_interests", "user_avatars", "email_verification_codes",
                        "user_saved_places", "route_completions", "route_ratings",
                        "user_blocks", "content_reports", "push_tokens", "deleted_accounts",
                        "friendships",
                        "route_live_locations",
                        "direct_messages",
                        "user_follows", "user_privacy_settings",
                        "route_likes", "route_comments", "route_difficulties",
                        "events", "event_participants",
                        "server_notifications",
                        "game_sessions", "game_bots", "user_game_stats",
                    )
                    assertTrue(
                        tables.containsAll(required),
                        "missing tables: ${required - tables}"
                    )
                }
                st.executeQuery(
                    "SELECT version FROM flyway_schema_history WHERE success ORDER BY installed_rank DESC LIMIT 1"
                ).use { rs ->
                    assertTrue(rs.next())
                    assertEquals("33", rs.getString(1))
                }
                st.executeQuery(
                    "SELECT count(*) FROM flyway_schema_history WHERE success = false"
                ).use { rs ->
                    assertTrue(rs.next())
                    assertEquals(0, rs.getInt(1))
                }
                // Key constraints added by the later migrations.
                st.executeQuery(
                    "SELECT count(*) FROM information_schema.table_constraints " +
                        "WHERE table_schema='public' AND constraint_name IN " +
                        "('users_availability_status_check','routes_visibility_check','content_reports_target_type_check')"
                ).use { rs ->
                    assertTrue(rs.next())
                    assertEquals(3, rs.getInt(1))
                }
                // V29: notification inbox columns exist.
                st.executeQuery(
                    "SELECT count(*) FROM information_schema.columns " +
                        "WHERE table_schema='public' AND table_name='server_notifications' AND column_name IN " +
                        "('user_id','type','title','body','actor_id','actor_name','route_id','route_title'," +
                        "'invite_code','created_at','read_at')"
                ).use { rs ->
                    assertTrue(rs.next())
                    assertEquals(11, rs.getInt(1))
                }
                // V30: direct-message photo link + media peer column.
                st.executeQuery(
                    "SELECT count(*) FROM information_schema.columns " +
                        "WHERE table_schema='public' AND " +
                        "((table_name='direct_messages' AND column_name='image_url') OR " +
                        "(table_name='user_media' AND column_name='direct_peer_id'))"
                ).use { rs ->
                    assertTrue(rs.next())
                    assertEquals(2, rs.getInt(1))
                }
                // V31: routes keep the 10000 default; events gain a validated capacity column.
                st.executeQuery(
                    "SELECT column_default FROM information_schema.columns " +
                        "WHERE table_schema='public' AND table_name='routes' AND column_name='max_participants'"
                ).use { rs ->
                    assertTrue(rs.next())
                    assertEquals("10000", rs.getString(1))
                }
                st.executeQuery(
                    "SELECT column_default, is_nullable FROM information_schema.columns " +
                        "WHERE table_schema='public' AND table_name='events' AND column_name='max_participants'"
                ).use { rs ->
                    assertTrue(rs.next())
                    assertEquals("10000", rs.getString(1))
                    assertEquals("NO", rs.getString(2))
                }
                st.executeQuery(
                    "SELECT count(*) FROM information_schema.table_constraints " +
                        "WHERE table_schema='public' AND constraint_name='events_max_participants_check'"
                ).use { rs ->
                    assertTrue(rs.next())
                    assertEquals(1, rs.getInt(1))
                }
                // V32: friend request/accepted types are part of the inbox CHECK.
                st.executeQuery(
                    "SELECT pg_get_constraintdef(oid) FROM pg_constraint " +
                        "WHERE conname='server_notifications_type_check'"
                ).use { rs ->
                    assertTrue(rs.next(), "server_notifications_type_check missing")
                    val definition = rs.getString(1)
                    assertTrue(definition.contains("FRIEND_REQUEST"), definition)
                    assertTrue(definition.contains("FRIEND_ACCEPTED"), definition)
                }
                // V33: game tables and their key columns exist.
                st.executeQuery(
                    "SELECT count(*) FROM information_schema.columns " +
                        "WHERE table_schema='public' AND table_name='game_sessions' AND column_name IN " +
                        "('user_id','mode','status','started_at','finished_at','last_location_at','last_lat'," +
                        "'last_lon','outside_since','distance_meters','bots_caught','batch','score'," +
                        "'finish_reason','result_json')"
                ).use { rs ->
                    assertTrue(rs.next())
                    assertEquals(15, rs.getInt(1))
                }
                st.executeQuery(
                    "SELECT count(*) FROM information_schema.columns " +
                        "WHERE table_schema='public' AND table_name='game_bots' AND column_name IN " +
                        "('session_id','batch','slot','name','color','speed_kmh','latitude','longitude'," +
                        "'leg_geometry','leg_distance_meters','leg_started_at','pause_until','caught_at')"
                ).use { rs ->
                    assertTrue(rs.next())
                    assertEquals(13, rs.getInt(1))
                }
                st.executeQuery(
                    "SELECT count(*) FROM information_schema.columns " +
                        "WHERE table_schema='public' AND table_name='user_game_stats' AND column_name IN " +
                        "('user_id','total_score','total_distance_meters','bots_caught','games_played','updated_at')"
                ).use { rs ->
                    assertTrue(rs.next())
                    assertEquals(6, rs.getInt(1))
                }
                st.executeQuery(
                    "SELECT data_type FROM information_schema.columns " +
                        "WHERE table_schema='public' AND table_name='game_bots' AND column_name='leg_geometry'"
                ).use { rs ->
                    assertTrue(rs.next())
                    assertEquals("jsonb", rs.getString(1))
                }
                st.executeQuery(
                    "SELECT count(*) FROM pg_indexes " +
                        "WHERE schemaname='public' AND indexname='game_sessions_one_active_per_user'"
                ).use { rs ->
                    assertTrue(rs.next())
                    assertEquals(1, rs.getInt(1))
                }
            }
        }
    }

    @Test
    fun `event join enforces capacity atomically and existing participants stay idempotent`() {
        val url = System.getenv("POSTGRES_TEST_DB_URL")?.trim().orEmpty()
        assumeTrue("POSTGRES_TEST_DB_URL is not set — skipping PostgreSQL integration test", url.isNotEmpty())
        val user = System.getenv("POSTGRES_TEST_DB_USER")?.trim().orEmpty()
        val password = System.getenv("POSTGRES_TEST_DB_PASSWORD").orEmpty()

        Flyway.configure()
            .dataSource(url, user, password)
            .locations("classpath:db/migration")
            .load()
            .migrate()

        Database.connect(url, driver = "org.postgresql.Driver", user = user, password = password)
        val now = OffsetDateTime.now(ZoneOffset.UTC)
        val suffix = UUID.randomUUID().toString().replace("-", "").take(8)
        val creatorId = insertUser(url, user, password, "event-creator-$suffix")
        val candidates = (1..6).map { insertUser(url, user, password, "event-joiner-$suffix-$it") }
        val repository = ExposedEventRepository()

        val eventId = runBlocking {
            repository.create(
                creatorId = creatorId,
                event = ValidatedEvent(
                    title = "Вместимость $suffix",
                    description = null,
                    locationName = null,
                    latitude = null,
                    longitude = null,
                    startsAt = now.plusDays(1),
                    durationMinutes = 120,
                    recurrence = "NONE",
                    recurrenceUntil = null,
                    maxParticipants = 3,
                ),
                now = now,
            )
        }

        // Creator already counts: capacity 3 leaves exactly two slots for six
        // concurrent joiners. Row locking on the event serializes the check+insert,
        // so no more than two can win regardless of timing.
        val results = runBlocking {
            coroutineScope {
                candidates.map { userId ->
                    async(Dispatchers.IO) { repository.join(eventId, userId, now) }
                }.awaitAll()
            }
        }
        assertEquals(2, results.count { it is EventJoinResult.Joined && it.created })
        assertEquals(4, results.count { it is EventJoinResult.Full })
        assertEquals(0, results.count { it is EventJoinResult.Joined && !it.created })

        // Full event: an existing participant (the creator) stays idempotent...
        val creatorRepeat = runBlocking { repository.join(eventId, creatorId, now) }
        assertTrue(creatorRepeat is EventJoinResult.Joined && !creatorRepeat.created)
        // ...and so does a joiner who won a slot.
        val winnerIndex = results.indexOfFirst { it is EventJoinResult.Joined && it.created }
        val winnerId = candidates[winnerIndex]
        val winnerRepeat = runBlocking { repository.join(eventId, winnerId, now) }
        assertTrue(winnerRepeat is EventJoinResult.Joined && !winnerRepeat.created)
        // A rejected user is not a participant and is rejected again.
        val loserIndex = results.indexOfFirst { it is EventJoinResult.Full }
        val loserId = candidates[loserIndex]
        assertTrue(runBlocking { repository.join(eventId, loserId, now) } is EventJoinResult.Full)

        val details = runBlocking { repository.get(eventId, creatorId) }!!
        assertEquals(3, details.participantsCount)
        assertEquals(3, details.record.maxParticipants)
        assertTrue(details.joined)
    }

    @Test
    fun `notification inbox cursor and read flags plus direct media columns round-trip on postgres`() {
        val url = System.getenv("POSTGRES_TEST_DB_URL")?.trim().orEmpty()
        assumeTrue("POSTGRES_TEST_DB_URL is not set — skipping PostgreSQL integration test", url.isNotEmpty())
        val user = System.getenv("POSTGRES_TEST_DB_USER")?.trim().orEmpty()
        val password = System.getenv("POSTGRES_TEST_DB_PASSWORD").orEmpty()

        Flyway.configure()
            .dataSource(url, user, password)
            .locations("classpath:db/migration")
            .load()
            .migrate()

        Database.connect(url, driver = "org.postgresql.Driver", user = user, password = password)
        val now = OffsetDateTime.now(ZoneOffset.UTC)
        val suffix = UUID.randomUUID().toString().replace("-", "").take(8)
        val alice = insertUser(url, user, password, "inbox-alice-$suffix")
        val bob = insertUser(url, user, password, "inbox-bob-$suffix")

        val notifications = ExposedServerNotificationRepository()
        val inserted = runBlocking {
            notifications.createAll(
                listOf(
                    NewServerNotification(
                        userId = alice,
                        type = NotificationType.DIRECT_MESSAGE,
                        title = "Новое сообщение",
                        body = "bob: Привет",
                        actorId = bob,
                        actorName = "bob",
                        createdAt = now,
                    ),
                    NewServerNotification(
                        userId = alice,
                        type = NotificationType.ROUTE_INVITE,
                        title = "Приглашение в маршрут",
                        body = "bob приглашает в маршрут «Прогулка». Код: ABC123",
                        actorId = bob,
                        actorName = "bob",
                        routeId = 42L,
                        routeTitle = "Прогулка",
                        inviteCode = "ABC123",
                        createdAt = now.plusSeconds(1),
                    ),
                    NewServerNotification(
                        userId = alice,
                        type = NotificationType.ROUTE_CANCELLED,
                        title = "Маршрут отменён",
                        body = "Маршрут отменён",
                        actorId = bob,
                        actorName = "bob",
                        routeId = 42L,
                        routeTitle = "Прогулка",
                        createdAt = now.plusSeconds(2),
                    ),
                    NewServerNotification(
                        userId = bob,
                        type = NotificationType.DIRECT_MESSAGE,
                        title = "Новое сообщение",
                        body = "alice: Привет",
                        actorId = alice,
                        actorName = "alice",
                        createdAt = now.plusSeconds(3),
                    ),
                ),
            )
        }
        assertEquals(4, inserted)

        // Latest `limit` for one user, ascending by id; other users' rows are excluded.
        val allAlice = runBlocking { notifications.list(alice, null, 10) }
        assertEquals(3, allAlice.size)
        assertEquals(
            listOf(
                NotificationType.DIRECT_MESSAGE,
                NotificationType.ROUTE_INVITE,
                NotificationType.ROUTE_CANCELLED,
            ),
            allAlice.map { it.type },
        )
        assertEquals(allAlice.map { it.id }.sorted(), allAlice.map { it.id })
        assertTrue(allAlice.none { it.read })
        val invite = allAlice[1]
        assertEquals(42L, invite.routeId)
        assertEquals("Прогулка", invite.routeTitle)
        assertEquals("ABC123", invite.inviteCode)
        assertEquals(bob, invite.actorId)
        assertEquals("bob", invite.actorName)
        assertEquals("bob: Привет", allAlice[0].body)

        val latestTwo = runBlocking { notifications.list(alice, null, 2) }
        assertEquals(listOf(allAlice[1].id, allAlice[2].id), latestTwo.map { it.id })

        // afterId cursor: strictly greater ids ascending.
        val afterFirst = runBlocking { notifications.list(alice, allAlice[0].id, 10) }
        assertEquals(listOf(allAlice[1].id, allAlice[2].id), afterFirst.map { it.id })
        assertTrue(runBlocking { notifications.list(alice, allAlice[2].id, 10) }.isEmpty())
        val afterZero = runBlocking { notifications.list(alice, 0L, 10) }
        assertEquals(allAlice.map { it.id }, afterZero.map { it.id })

        val bobRows = runBlocking { notifications.list(bob, null, 10) }
        assertEquals(1, bobRows.size)
        assertEquals("alice: Привет", bobRows.single().body)

        // Mark-read only touches the current user's unread rows (duplicates/foreign ids ignored).
        val marked = runBlocking {
            notifications.markRead(
                alice,
                listOf(allAlice[0].id, allAlice[0].id, bobRows.single().id),
                now.plusSeconds(10),
            )
        }
        assertEquals(1, marked)
        assertEquals(
            listOf(true, false, false),
            runBlocking { notifications.list(alice, null, 10) }.map { it.read },
        )
        assertTrue(!runBlocking { notifications.list(bob, null, 10) }.single().read)
        assertEquals(0, runBlocking { notifications.markRead(alice, listOf(allAlice[0].id), now) })
        assertEquals(
            listOf(true, false, false),
            runBlocking { notifications.list(alice, null, 10) }.map { it.read },
        )

        // V30: direct-chat media carries direct_peer_id and is hidden from listByUser.
        val mediaRepository = ExposedMediaRepository()
        val media = runBlocking {
            mediaRepository.create(
                NewMedia(
                    userId = alice,
                    routeId = null,
                    walkId = null,
                    directPeerId = bob,
                    kind = "PHOTO",
                    storagePath = "media-test/${UUID.randomUUID()}.jpg",
                    mimeType = "image/jpeg",
                    sizeBytes = 3,
                    latitude = null,
                    longitude = null,
                ),
            )
        }
        assertEquals(bob, media.directPeerId)
        assertTrue(runBlocking { mediaRepository.listByUser(alice, null, null) }.isEmpty())
        assertEquals(bob, runBlocking { mediaRepository.findActiveById(media.id) }!!.directPeerId)

        // V30: direct_messages.image_url round-trips for image-only messages.
        val directMessages = ExposedDirectMessageRepository()
        val imageUrl = "/api/v1/media/${media.id}/content"
        val message = runBlocking { directMessages.create(alice, bob, "", imageUrl) }
        assertEquals(imageUrl, message.imageUrl)
        assertEquals("", message.text)
        val listed = runBlocking { directMessages.list(bob, alice, null) }
        assertEquals(1, listed.size)
        assertEquals(imageUrl, listed.single().imageUrl)
        assertEquals(alice, listed.single().senderId)
    }

    @Test
    fun `game sessions, bot JSONB legs, idempotent finish and leaderboard round-trip on postgres`() {
        val url = System.getenv("POSTGRES_TEST_DB_URL")?.trim().orEmpty()
        assumeTrue("POSTGRES_TEST_DB_URL is not set — skipping PostgreSQL integration test", url.isNotEmpty())
        val user = System.getenv("POSTGRES_TEST_DB_USER")?.trim().orEmpty()
        val password = System.getenv("POSTGRES_TEST_DB_PASSWORD").orEmpty()

        Flyway.configure()
            .dataSource(url, user, password)
            .locations("classpath:db/migration")
            .load()
            .migrate()

        Database.connect(url, driver = "org.postgresql.Driver", user = user, password = password)
        val now = OffsetDateTime.now(ZoneOffset.UTC)
        val suffix = UUID.randomUUID().toString().replace("-", "").take(8)
        val aliceName = "game-alice-$suffix"
        val bobName = "game-bob-$suffix"
        val alice = insertUser(url, user, password, aliceName)
        val bob = insertUser(url, user, password, bobName)

        // V32: FRIEND_REQUEST/FRIEND_ACCEPTED pass the extended inbox CHECK.
        val notifications = ExposedServerNotificationRepository()
        val friendRows = runBlocking {
            notifications.createAll(
                listOf(
                    NewServerNotification(
                        userId = bob,
                        type = NotificationType.FRIEND_REQUEST,
                        title = "Заявка в друзья",
                        body = "alice хочет добавить вас в друзья",
                        actorId = alice,
                        actorName = "alice",
                        createdAt = now,
                    ),
                    NewServerNotification(
                        userId = alice,
                        type = NotificationType.FRIEND_ACCEPTED,
                        title = "Заявка принята",
                        body = "bob принял(а) вашу заявку в друзья",
                        actorId = bob,
                        actorName = "bob",
                        createdAt = now,
                    ),
                ),
            )
        }
        assertEquals(2, friendRows)
        val bobInbox = runBlocking { notifications.list(bob, null, 10) }
        val requestRow = bobInbox.first { it.type == NotificationType.FRIEND_REQUEST }
        assertEquals("alice хочет добавить вас в друзья", requestRow.body)
        assertEquals(alice, requestRow.actorId)
        assertEquals("alice", requestRow.actorName)
        assertTrue(requestRow.routeId == null && requestRow.routeTitle == null)
        val aliceInbox = runBlocking { notifications.list(alice, null, 10) }
        val acceptedRow = aliceInbox.first { it.type == NotificationType.FRIEND_ACCEPTED }
        assertEquals("Заявка принята", acceptedRow.title)
        assertEquals("bob принял(а) вашу заявку в друзья", acceptedRow.body)
        assertEquals(bob, acceptedRow.actorId)
        assertEquals("bob", acceptedRow.actorName)

        // V33: session + bot leg JSONB round-trip, one ACTIVE session per user.
        val games = ExposedGameRepository()
        val session = runBlocking { games.createSession(alice, "WALK", now, 59.9343, 30.3351) }!!
        assertEquals("ACTIVE", session.status)
        assertEquals(1, session.batch)
        assertNull(
            runBlocking { games.createSession(alice, "WALK", now, 59.9343, 30.3351) },
            "partial unique index must reject a second ACTIVE session",
        )
        val leg = BotLegPath(listOf(GeoPoint(59.9343, 30.3351), GeoPoint(59.9363, 30.3351)))
        val inserted = runBlocking {
            games.insertBots(
                listOf(
                    NewGameBot(
                        sessionId = session.id,
                        batch = 1,
                        slot = 4,
                        name = "Юань-3",
                        color = "#8B5CF6",
                        speedKmh = 4.5,
                        latitude = 59.9353,
                        longitude = 30.3360,
                        leg = leg,
                        legDistanceMeters = 222.4,
                        legStartedAt = now,
                        pauseUntil = now.plusSeconds(30),
                    ),
                ),
            )
        }
        assertEquals(1, inserted.size)
        assertEquals(leg, inserted.single().leg)
        val activeBots = runBlocking { games.listActiveBots(session.id, 1) }
        assertEquals(1, activeBots.size)
        assertEquals("Юань-3", activeBots.single().name)
        assertEquals("#8B5CF6", activeBots.single().color)
        assertEquals(leg, activeBots.single().leg)
        assertEquals(222.4, activeBots.single().legDistanceMeters, 0.0)

        // Catch the bot: caught bots disappear from the active batch.
        runBlocking {
            games.updateBots(
                listOf(
                    activeBots.single().copy(
                        latitude = 59.9354,
                        longitude = 30.3361,
                        caughtAt = now.plusSeconds(5),
                    ),
                ),
            )
        }
        assertTrue(runBlocking { games.listActiveBots(session.id, 1) }.isEmpty())

        // Finish: 500.5 m + 2 caught bots => 500 + 200 = 700 points.
        runBlocking {
            games.updateSession(
                session.copy(distanceMeters = 500.5, botsCaught = 2, score = 700),
            )
        }
        val outcome = runBlocking {
            games.finalizeSession(session.id, alice, now.plusMinutes(1), "USER_FINISHED")
        }!!
        assertFalse(outcome.alreadyFinished)
        val result = outcome.result
        assertEquals(500, result.distancePoints)
        assertEquals(200, result.botPoints)
        assertEquals(700, result.score)
        assertEquals(700L, result.totalScore)
        assertEquals(1, result.gamesPlayed)
        assertEquals(2, result.botsCaughtTotal)
        assertEquals("USER_FINISHED", result.finishReason)
        assertEquals(500.5, result.distanceMeters, 0.0)
        assertTrue(result.rank != null && result.totalPlayers >= 1)

        // Repeat finish returns the stored snapshot and never double-adds stats.
        val repeat = runBlocking {
            games.finalizeSession(session.id, alice, now.plusMinutes(2), "OUTSIDE_CITY")
        }!!
        assertTrue(repeat.alreadyFinished)
        assertEquals(result, repeat.result)
        val aliceStats = runBlocking { games.statsFor(alice) }!!
        assertEquals(700L, aliceStats.totalScore)
        assertEquals(500.5, aliceStats.totalDistanceMeters, 0.0)
        assertEquals(2, aliceStats.botsCaught)
        assertEquals(1, aliceStats.gamesPlayed)
        assertEquals(aliceName, aliceStats.username)

        // Bob finishes a smaller game: Alice ranks above Bob.
        val bobSession = runBlocking { games.createSession(bob, "BIKE", now, 59.9343, 30.3351) }!!
        runBlocking { games.updateSession(bobSession.copy(distanceMeters = 300.0, botsCaught = 0)) }
        val bobOutcome = runBlocking {
            games.finalizeSession(bobSession.id, bob, now.plusSeconds(30), "USER_FINISHED")
        }!!
        assertEquals(300L, bobOutcome.result.totalScore)
        assertEquals(1, bobOutcome.result.gamesPlayed)

        val ranked = runBlocking { games.listRankedPlayers() }
        val aliceIndex = ranked.indexOfFirst { it.userId == alice }
        val bobIndex = ranked.indexOfFirst { it.userId == bob }
        assertTrue(aliceIndex >= 0 && bobIndex >= 0, "both players must be ranked")
        assertTrue(aliceIndex < bobIndex, "Alice (700) must rank above Bob (300)")
        assertEquals(aliceIndex + 1, result.rank)
        assertEquals(bobIndex + 1, bobOutcome.result.rank)
        // Snapshot semantics: Alice's result was built before Bob finished, Bob's
        // after both are ranked; neither is rewritten later.
        assertEquals(ranked.size - 1, result.totalPlayers)
        assertEquals(ranked.size, bobOutcome.result.totalPlayers)
        assertEquals(aliceName, ranked[aliceIndex].username)
        assertEquals(700L, ranked[aliceIndex].totalScore)
        assertEquals(bobName, ranked[bobIndex].username)
    }

    private fun insertUser(url: String, user: String, password: String, name: String): Long =
        DriverManager.getConnection(url, user, password).use { connection ->
            connection.prepareStatement(
                "INSERT INTO users (email, password_hash, username, friend_code) " +
                    "VALUES (?, ?, ?, ?) RETURNING id"
            ).use { statement ->
                statement.setString(1, "$name@example.com")
                statement.setString(2, "integration-test-not-a-real-hash")
                statement.setString(3, name.take(50))
                statement.setString(4, "WT-" + UUID.randomUUID().toString().replace("-", "").take(12).uppercase())
                statement.executeQuery().use { rs ->
                    assertTrue(rs.next())
                    rs.getLong(1)
                }
            }
        }
}
