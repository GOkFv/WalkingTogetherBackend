package com.walkingtogether.core.database

import com.walkingtogether.core.config.DatabaseSettings
import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import org.flywaydb.core.Flyway
import org.jetbrains.exposed.sql.Database
import org.slf4j.LoggerFactory

/**
 * Owns the HikariCP pool, runs Flyway migrations on startup and exposes a health probe.
 *
 * The database schema is created/upgraded only by Flyway (`src/main/resources/db/migration`),
 * never by Exposed `SchemaUtils`.
 */
object DatabaseFactory {

    private val log = LoggerFactory.getLogger(DatabaseFactory::class.java)

    @Volatile
    private var dataSource: HikariDataSource? = null

    fun init(settings: DatabaseSettings) {
        check(dataSource == null) { "DatabaseFactory is already initialized" }

        val pool = HikariDataSource(
            HikariConfig().apply {
                jdbcUrl = settings.url
                driverClassName = "org.postgresql.Driver"
                username = settings.user
                password = settings.password
                maximumPoolSize = 10
                minimumIdle = 2
                connectionTimeout = 10_000
                validationTimeout = 5_000
                idleTimeout = 600_000
                maxLifetime = 1_800_000
                initializationFailTimeout = 10_000
                poolName = "walking-db"
            }
        )

        try {
            val migrated = Flyway.configure()
                .dataSource(pool)
                .locations("classpath:db/migration")
                .baselineOnMigrate(true)
                .baselineVersion("1")
                .validateMigrationNaming(true)
                .load()
                .migrate()
            log.info("Flyway applied {} migration(s)", migrated.migrationsExecuted)

            Database.connect(pool)
            dataSource = pool
            log.info("Database pool initialized")
        } catch (e: Exception) {
            pool.close()
            throw e
        }
    }

    /** `SELECT 1` health probe. Never throws. */
    fun ping(): Boolean {
        val pool = dataSource ?: return false
        return try {
            pool.connection.use { connection ->
                connection.createStatement().use { statement ->
                    statement.executeQuery("SELECT 1").use { rs -> rs.next() }
                }
            }
        } catch (e: Exception) {
            log.warn("Database health check failed: {}", e.message)
            false
        }
    }

    fun close() {
        dataSource?.close()
        dataSource = null
    }
}
