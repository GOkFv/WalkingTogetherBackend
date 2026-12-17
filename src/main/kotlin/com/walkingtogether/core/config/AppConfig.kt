package com.walkingtogether.core.config

/**
 * Thrown when the process environment does not contain a usable configuration.
 * The message is safe to print: it never contains secret values.
 */
class ConfigurationException(message: String) : IllegalStateException(message)

data class DatabaseSettings(
    val url: String,
    val user: String,
    val password: String,
)

data class JwtSettings(
    val secret: String,
    val issuer: String,
    val audience: String,
    val ttlMinutes: Long,
)

/**
 * RuStore Push settings. Both values are optional: when either is blank the
 * sender is disabled (no-op) and the backend still starts without push.
 */
data class PushSettings(
    val projectId: String,
    val serviceToken: String,
) {
    val enabled: Boolean get() = projectId.isNotBlank() && serviceToken.isNotBlank()
}

/** Local disk storage for user media. Only the root is configurable; size limits are code constants. */
data class MediaSettings(
    val root: String,
)

/**
 * Application configuration read exclusively from environment variables.
 *
 * Required (no defaults, fail-fast):
 *  - `JWT_SECRET`   — HMAC256 signing key, at least 32 characters
 *  - `DB_PASSWORD`  — database password
 *
 * Optional (local-development defaults):
 *  - `DB_URL`            = jdbc:postgresql://127.0.0.1:5432/walking_db
 *  - `DB_USER`           = walking
 *  - `JWT_ISSUER`        = walkingtogether
 *  - `JWT_AUDIENCE`      = walkingtogether
 *  - `JWT_TTL_MINUTES`   = 60
 *  - `PORT`              = 8080 (also applied by application.conf)
 *  - `RUSTORE_PUSH_PROJECT_ID`    — blank/unset = RuStore push disabled
 *  - `RUSTORE_PUSH_SERVICE_TOKEN` — blank/unset = RuStore push disabled
 *  - `MEDIA_ROOT`        = ./data/media — directory for uploaded photos/videos
 *  - `OSRM_URL`          — blank/unset = map matching disabled; in Docker it is
 *    `http://osrm:5000` (internal OSRM with the foot profile)
 */
object AppConfig {

    const val MIN_JWT_SECRET_LENGTH = 32
    const val DEFAULT_MEDIA_ROOT = "./data/media"

    private const val DEFAULT_DB_URL = "jdbc:postgresql://127.0.0.1:5432/walking_db"
    private const val DEFAULT_DB_USER = "walking"
    private const val DEFAULT_JWT_ISSUER = "walkingtogether"
    private const val DEFAULT_JWT_AUDIENCE = "walkingtogether"
    private const val DEFAULT_JWT_TTL_MINUTES = 60L
    private const val DEFAULT_PORT = 8080

    data class Config(
        val database: DatabaseSettings,
        val jwt: JwtSettings,
        val port: Int,
        val push: PushSettings,
        val media: MediaSettings,
        val osrmUrl: String? = null,
    )

    fun load(env: Map<String, String> = System.getenv()): Config {
        val errors = mutableListOf<String>()

        val jwtSecret = env["JWT_SECRET"]?.trim().orEmpty()
        when {
            jwtSecret.isEmpty() ->
                errors += "JWT_SECRET is not set. Generate one with: openssl rand -hex 32"
            jwtSecret.length < MIN_JWT_SECRET_LENGTH ->
                errors += "JWT_SECRET is too short (${jwtSecret.length} chars), at least $MIN_JWT_SECRET_LENGTH are required"
        }

        val dbPassword = env["DB_PASSWORD"]?.takeIf { it.isNotBlank() }
        if (dbPassword == null) {
            errors += "DB_PASSWORD is not set"
        }

        if (errors.isNotEmpty()) {
            throw ConfigurationException(
                buildString {
                    appendLine("Invalid environment configuration:")
                    errors.forEach { appendLine("  - $it") }
                    append("See .env.example and README.md for the full list of variables.")
                }
            )
        }

        return Config(
            database = DatabaseSettings(
                url = env["DB_URL"]?.takeIf { it.isNotBlank() } ?: DEFAULT_DB_URL,
                user = env["DB_USER"]?.takeIf { it.isNotBlank() } ?: DEFAULT_DB_USER,
                password = dbPassword!!,
            ),
            jwt = JwtSettings(
                secret = jwtSecret,
                issuer = env["JWT_ISSUER"]?.takeIf { it.isNotBlank() } ?: DEFAULT_JWT_ISSUER,
                audience = env["JWT_AUDIENCE"]?.takeIf { it.isNotBlank() } ?: DEFAULT_JWT_AUDIENCE,
                ttlMinutes = env["JWT_TTL_MINUTES"]?.toLongOrNull()?.takeIf { it > 0 }
                    ?: DEFAULT_JWT_TTL_MINUTES,
            ),
            port = env["PORT"]?.toIntOrNull()?.takeIf { it in 1..65535 } ?: DEFAULT_PORT,
            // Push is optional: not listed in `errors`, so a missing pair never
            // blocks local startup. Secrets are never logged.
            push = PushSettings(
                projectId = env["RUSTORE_PUSH_PROJECT_ID"]?.trim().orEmpty(),
                serviceToken = env["RUSTORE_PUSH_SERVICE_TOKEN"]?.trim().orEmpty(),
            ),
            media = MediaSettings(
                root = env["MEDIA_ROOT"]?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_MEDIA_ROOT,
            ),
            osrmUrl = env["OSRM_URL"]?.trim()?.takeIf { it.isNotEmpty() },
        )
    }
}
