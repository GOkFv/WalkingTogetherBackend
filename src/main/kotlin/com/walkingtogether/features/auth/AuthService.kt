package com.walkingtogether.features.auth

import com.walkingtogether.core.http.ConflictException
import com.walkingtogether.core.http.NotFoundException
import com.walkingtogether.core.http.UnauthorizedException
import com.walkingtogether.core.http.RateLimiter
import com.walkingtogether.core.security.JwtService
import com.walkingtogether.core.security.PasswordHasher
import com.walkingtogether.features.auth.models.AuthResponse
import com.walkingtogether.features.auth.models.LoginRequest
import com.walkingtogether.features.auth.models.RegisterRequest
import com.walkingtogether.features.auth.models.UserResponse
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.exposed.exceptions.ExposedSQLException
import java.sql.SQLException

/**
 * Authentication business logic. All blocking work (BCrypt and JDBC via [AuthRepository])
 * runs on an IO dispatcher; methods are suspend and can be safely called from Ktor handlers.
 */
class AuthService(
    private val repository: AuthRepository,
    val jwtService: JwtService,
    private val hasher: PasswordHasher = PasswordHasher(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val rateLimiter: RateLimiter = RateLimiter(),
) {

    /** Used to keep login timing similar for existing and non-existing accounts. */
    private val dummyPasswordHash: String by lazy {
        hasher.hash("timing-equalizer-not-a-real-password")
    }

    suspend fun register(request: RegisterRequest): AuthResponse {
        val registration = AuthValidation.validateRegister(request)
        // Per-email limit (10 registrations/hour): slows down automated account creation
        // without blocking normal retries after a validation/typo fix.
        rateLimiter.check("register:${registration.email}", limit = 10, windowSeconds = 3_600)

        val alreadyExists = withContext(ioDispatcher) {
            repository.emailExists(registration.email)
        }
        if (alreadyExists) throw emailAlreadyRegistered()

        val passwordHash = withContext(ioDispatcher) {
            hasher.hash(registration.password)
        }

        val userId = try {
            withContext(ioDispatcher) {
                repository.createUser(
                    email = registration.email,
                    passwordHash = passwordHash,
                    username = registration.username,
                )
            }
        } catch (e: ExposedSQLException) {
            // Race with a concurrent registration: the unique index is the source of truth.
            if (e.isUniqueViolation()) throw emailAlreadyRegistered() else throw e
        }

        return AuthResponse(token = jwtService.generateToken(userId))
    }

    suspend fun login(request: LoginRequest): AuthResponse {
        val (email, password) = AuthValidation.validateLogin(request.email, request.password)
        // 10 attempts / 5 minutes per account. The actual IP limit belongs to the
        // reverse proxy (Caddy) or a future distributed limiter.
        rateLimiter.check("login:$email", limit = 10, windowSeconds = 300)

        val user = withContext(ioDispatcher) { repository.findByEmail(email) }

        val passwordMatches = withContext(ioDispatcher) {
            hasher.verify(password, user?.passwordHash ?: dummyPasswordHash)
        }

        if (user == null || !passwordMatches) throw invalidCredentials()

        return AuthResponse(token = jwtService.generateToken(user.id, tokenVersion = user.tokenVersion))
    }

    /**
     * A password reset bumps `users.token_version`; tokens issued before it stop
     * validating even though their exp claim is still in the future.
     * Missing users are left to endpoint-level 404 handling (keeps token-only
     * tests and deleted-account responses unchanged).
     */
    suspend fun isTokenVersionValid(userId: Long, tokenVersion: Int): Boolean =
        withContext(ioDispatcher) {
            if (repository.isAccountDeleted(userId)) return@withContext false
            val user = repository.findById(userId) ?: return@withContext true
            user.tokenVersion == tokenVersion
        }

    /**
     * Irreversible account deletion. Password confirmation and a small per-account
     * attempt limit protect against misuse of a stolen session token.
     */
    suspend fun deleteAccount(userId: Long, password: String) {
        rateLimiter.check("account-delete:$userId", limit = 5, windowSeconds = 600)
        val user = withContext(ioDispatcher) { repository.findById(userId) }
            ?: throw NotFoundException("User not found")
        val matches = withContext(ioDispatcher) {
            hasher.verify(password, user.passwordHash)
        }
        if (!matches) throw UnauthorizedException("Invalid password", "invalid_password")
        withContext(ioDispatcher) { repository.deleteUser(userId) }
    }

    suspend fun getMe(userId: Long): UserResponse {
        val user = withContext(ioDispatcher) { repository.findById(userId) }
            ?: throw NotFoundException("User not found")

        return UserResponse(
            id = user.id,
            email = user.email,
            username = user.username,
            emailVerified = user.emailVerified,
        )
    }

    private fun emailAlreadyRegistered(): ConflictException =
        ConflictException("Email is already registered", "email_already_exists")

    private fun invalidCredentials(): UnauthorizedException =
        UnauthorizedException("Invalid email or password", "invalid_credentials")

    private fun Throwable.isUniqueViolation(): Boolean =
        generateSequence(this) { it.cause }
            .filterIsInstance<SQLException>()
            .any { it.sqlState == UNIQUE_VIOLATION_SQL_STATE }

    private companion object {
        const val UNIQUE_VIOLATION_SQL_STATE = "23505"
    }
}
