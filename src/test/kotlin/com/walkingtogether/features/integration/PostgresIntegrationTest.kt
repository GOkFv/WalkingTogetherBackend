package com.walkingtogether.features.integration

import com.walkingtogether.features.events.EventJoinResult
import com.walkingtogether.features.events.ExposedEventRepository
import com.walkingtogether.features.events.ValidatedEvent
import com.walkingtogether.features.media.ExposedMediaRepository
import com.walkingtogether.features.media.NewMedia
import com.walkingtogether.features.messages.ExposedDirectMessageRepository
import com.walkingtogether.features.notifications.ExposedServerNotificationRepository
import com.walkingtogether.features.notifications.NewServerNotification
import com.walkingtogether.features.notifications.NotificationType
import com.walkingtogether.features.walks.ExposedWalkRepository
import com.walkingtogether.features.walks.NewTrackPoint
import com.walkingtogether.features.walks.NewWalk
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
                    assertEquals("35", rs.getString(1))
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
                // V35: explicit recording-segment boundary, non-null and FALSE for existing rows.
                st.executeQuery(
                    "SELECT data_type, is_nullable, column_default FROM information_schema.columns " +
                        "WHERE table_schema='public' AND table_name='walk_track_points' " +
                        "AND column_name='starts_new_segment'"
                ).use { rs ->
                    assertTrue(rs.next(), "walk_track_points.starts_new_segment missing")
                    assertEquals("boolean", rs.getString(1))
                    assertEquals("NO", rs.getString(2))
                    assertEquals("false", rs.getString(3))
                }
            }
        }
    }

    @Test
    fun `walk track points round-trip explicit segment boundaries on postgres`() {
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
        val ownerId = insertUser(url, user, password, "walk-owner-$suffix")
        val repository = ExposedWalkRepository()
        val walk = runBlocking {
            repository.create(
                ownerId,
                NewWalk(
                    clientId = null,
                    routeId = null,
                    mode = "WALK",
                    title = "Segments $suffix",
                    startedAt = now,
                ),
            )
        }

        val inserted = runBlocking {
            repository.insertTrackPoints(
                walk.id,
                listOf(
                    NewTrackPoint(
                        seq = 0,
                        latitude = 59.9,
                        longitude = 30.3,
                        recordedAt = now,
                        accuracy = 5.0,
                    ),
                    NewTrackPoint(
                        seq = 1,
                        latitude = 59.9001,
                        longitude = 30.3001,
                        recordedAt = now.plusSeconds(10),
                        accuracy = 5.0,
                    ),
                    NewTrackPoint(
                        seq = 2,
                        latitude = 59.9002,
                        longitude = 30.3002,
                        recordedAt = now.plusSeconds(20),
                        accuracy = 8.0,
                        startsNewSegment = true,
                    ),
                    NewTrackPoint(
                        seq = 3,
                        latitude = 59.9003,
                        longitude = 30.3003,
                        recordedAt = now.plusSeconds(30),
                        accuracy = null,
                    ),
                ),
            )
        }
        assertEquals(4, inserted)

        val stored = runBlocking { repository.listTrackPoints(walk.id) }
        assertEquals(listOf(0, 1, 2, 3), stored.map { it.seq })
        assertEquals(listOf(false, false, true, false), stored.map { it.startsNewSegment })
        assertEquals(listOf(5.0, 5.0, 8.0, null), stored.map { it.accuracy })
        assertEquals(59.9002, stored[2].latitude, 1e-9)

        // A legacy write that omits the column still gets FALSE from the DB default.
        DriverManager.getConnection(url, user, password).use { connection ->
            connection.prepareStatement(
                "INSERT INTO walk_track_points (walk_id, seq, latitude, longitude, recorded_at) " +
                    "VALUES (?, ?, ?, ?, ?)"
            ).use { statement ->
                statement.setLong(1, walk.id)
                statement.setInt(2, 4)
                statement.setDouble(3, 59.9004)
                statement.setDouble(4, 30.3004)
                statement.setObject(5, now.plusSeconds(40))
                statement.executeUpdate()
            }
        }
        val afterLegacy = runBlocking { repository.listTrackPoints(walk.id) }
        assertEquals(
            listOf(false, false, true, false, false),
            afterLegacy.map { it.startsNewSegment },
        )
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

        // V32: FRIEND_REQUEST/FRIEND_ACCEPTED pass the extended inbox CHECK and
        // round-trip with actor fields and no route data (fallback when push is off).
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
                        createdAt = now.plusSeconds(20),
                    ),
                    NewServerNotification(
                        userId = alice,
                        type = NotificationType.FRIEND_ACCEPTED,
                        title = "Заявка принята",
                        body = "bob принял(а) вашу заявку в друзья",
                        actorId = bob,
                        actorName = "bob",
                        createdAt = now.plusSeconds(21),
                    ),
                ),
            )
        }
        assertEquals(2, friendRows)
        val friendRequestRow = runBlocking { notifications.list(bob, null, 10) }
            .first { it.type == NotificationType.FRIEND_REQUEST }
        assertEquals("alice хочет добавить вас в друзья", friendRequestRow.body)
        assertEquals(alice, friendRequestRow.actorId)
        assertEquals("alice", friendRequestRow.actorName)
        assertTrue(friendRequestRow.routeId == null && friendRequestRow.routeTitle == null)
        val friendAcceptedRow = runBlocking { notifications.list(alice, null, 10) }
            .first { it.type == NotificationType.FRIEND_ACCEPTED }
        assertEquals("Заявка принята", friendAcceptedRow.title)
        assertEquals("bob принял(а) вашу заявку в друзья", friendAcceptedRow.body)
        assertEquals(bob, friendAcceptedRow.actorId)
        assertEquals("bob", friendAcceptedRow.actorName)
        assertTrue(friendAcceptedRow.routeId == null && friendAcceptedRow.routeTitle == null)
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
