package com.walkingtogether.features.integration

import org.flywaydb.core.Flyway
import org.junit.Assume.assumeTrue
import java.sql.DriverManager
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
                    assertEquals("28", rs.getString(1))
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
            }
        }
    }
}
