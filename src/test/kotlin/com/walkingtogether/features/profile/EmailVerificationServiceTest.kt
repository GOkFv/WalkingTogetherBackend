package com.walkingtogether.features.profile

import com.walkingtogether.core.http.ApiException
import com.walkingtogether.core.http.ConflictException
import com.walkingtogether.core.http.UnauthorizedException
import com.walkingtogether.core.http.ValidationException
import com.walkingtogether.core.security.PasswordHasher
import com.walkingtogether.features.auth.InMemoryAuthRepository
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.time.Clock
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EmailVerificationServiceTest {

    private val hasher = PasswordHasher(cost = 4)
    private val authRepo = InMemoryAuthRepository()
    private val profileRepo = InMemoryProfileRepository()
    private val codeRepo = InMemoryEmailCodeRepository()
    private val mailer = FakeEmailSender()
    private val clock = MutableClock(Instant.parse("2026-12-17T19:00:00Z"))
    private val service = EmailVerificationService(
        authRepository = authRepo,
        profileRepository = profileRepo,
        codeRepository = codeRepo,
        emailSender = mailer,
        passwordHasher = hasher,
        clock = clock,
        ioDispatcher = Dispatchers.Unconfined,
    )
    private var userId: Long = 0L

    private fun seed(email: String = "walker@example.com") = runBlocking<Unit> {
        val hash = hasher.hash("secret123")
        userId = authRepo.createUser(email, hash, "walker")
        profileRepo.seed(
            StoredProfile(
                id = userId, email = email, emailVerified = false, username = "walker",
                gender = null, birthDay = null, birthMonth = null, birthYear = null,
                bio = null, interests = emptyList(),
            )
        )
    }

    private fun codeFromLastMail(): String =
        Regex("\\b(\\d{6})\\b").find(mailer.lastBody)?.groupValues?.get(1)!!

    @Test
    fun `verify current email sends a hashed code and confirms it once`() = runBlocking<Unit> {
        seed()
        val sent = service.requestVerifyCurrent(userId)
        assertTrue(sent.sent)
        assertEquals(600, sent.expiresInSeconds)
        assertEquals(60, sent.resendAfterSeconds)
        assertEquals("walker@example.com", mailer.lastTo)
        assertTrue(mailer.lastBody.contains("Walk Together"))
        val code = codeFromLastMail()
        assertFalse(codeRepo.all().any { it.codeHash.contains(code) })

        assertFailsWith<ValidationException> {
            service.confirmVerifyCurrent(userId, ConfirmEmailCodeRequest("000000"))
        }
        assertEquals(1, codeRepo.latest(userId, "VERIFY_CURRENT", onlyUnused = true)?.attempts)

        service.confirmVerifyCurrent(userId, ConfirmEmailCodeRequest(code))
        assertTrue(profileRepo.getProfile(userId)!!.emailVerified)
        assertNull(codeRepo.latest(userId, "VERIFY_CURRENT", onlyUnused = true))

        assertFailsWith<ValidationException> {
            service.confirmVerifyCurrent(userId, ConfirmEmailCodeRequest(code))
        }
        assertFailsWith<ConflictException> {
            service.requestVerifyCurrent(userId)
        }
    }

    @Test
    fun `request is throttled and expired code is rejected`() = runBlocking<Unit> {
        seed()
        service.requestVerifyCurrent(userId)
        val firstCode = codeFromLastMail()
        val throttle = assertFailsWith<ConflictException> {
            service.requestVerifyCurrent(userId)
        }
        assertEquals("email_code_too_soon", throttle.errorCode)

        clock.advanceSeconds(601)
        // The old code is expired now.
        assertFailsWith<ValidationException> {
            service.confirmVerifyCurrent(userId, ConfirmEmailCodeRequest(firstCode))
        }
    }

    @Test
    fun `five wrong attempts block even the right code`() = runBlocking<Unit> {
        seed()
        service.requestVerifyCurrent(userId)
        val code = codeFromLastMail()
        repeat(5) {
            assertFailsWith<ValidationException> {
                service.confirmVerifyCurrent(userId, ConfirmEmailCodeRequest("000000"))
            }
        }
        assertFailsWith<ValidationException> {
            service.confirmVerifyCurrent(userId, ConfirmEmailCodeRequest(code))
        }
    }

    @Test
    fun `change email requires the current password and verifies the new address`() = runBlocking<Unit> {
        seed()
        val wrong = assertFailsWith<UnauthorizedException> {
            service.requestChangeEmail(userId, ChangeEmailRequest("new@example.com", "wrong-pass"))
        }
        assertEquals("invalid_password", wrong.errorCode)
        assertTrue(mailer.lastTo.isEmpty())

        val sent = service.requestChangeEmail(
            userId, ChangeEmailRequest("  New.Walker@Example.COM ", "secret123")
        )
        assertTrue(sent.sent)
        assertEquals("new.walker@example.com", mailer.lastTo)
        val code = codeFromLastMail()

        service.confirmChangeEmail(userId, ConfirmEmailCodeRequest(code))
        val changed = profileRepo.getProfile(userId)!!
        assertEquals("new.walker@example.com", changed.email)
        assertTrue(changed.emailVerified)
    }

    @Test
    fun `change email rejects invalid, same and already registered addresses`() = runBlocking<Unit> {
        seed()
        assertFailsWith<ValidationException> {
            service.requestChangeEmail(userId, ChangeEmailRequest("not-an-email", "secret123"))
        }
        assertFailsWith<ValidationException> {
            service.requestChangeEmail(userId, ChangeEmailRequest("walker@example.com", "secret123"))
        }
        // The service's own auth repository does not have the other address yet.
        val otherId = authRepo.createUser("taken@example.com", hasher.hash("secret123"), "taken")
        assertNotNull(otherId)
        val conflict = assertFailsWith<ConflictException> {
            service.requestChangeEmail(userId, ChangeEmailRequest("taken@example.com", "secret123"))
        }
        assertEquals("email_already_exists", conflict.errorCode)
    }

    @Test
    fun `mail delivery failure removes the new code and reports 503`() = runBlocking<Unit> {
        seed()
        mailer.failNext = true
        val error = assertFailsWith<ApiException> { service.requestVerifyCurrent(userId) }
        assertEquals(HttpStatusCode.ServiceUnavailable, error.status)
        assertEquals("email_delivery_unavailable", error.errorCode)
        assertTrue(codeRepo.all().isEmpty())

        // No cooldown was left behind by the failed attempt.
        mailer.failNext = false
        assertTrue(service.requestVerifyCurrent(userId).sent)
    }

    @Test
    fun `password reset changes the hash and does not consume code on a short password`() = runBlocking<Unit> {
        seed()
        val sent = service.requestPasswordReset("walker@example.com")
        assertTrue(sent.sent)
        assertEquals("walker@example.com", mailer.lastTo)
        val code = codeFromLastMail()

        assertFailsWith<ValidationException> {
            service.confirmPasswordReset(ResetPasswordRequest("walker@example.com", code, "123"))
        }
        assertNotNull(codeRepo.latest(userId, "RESET_PASSWORD", onlyUnused = true))

        service.confirmPasswordReset(ResetPasswordRequest("walker@example.com", code, "new-secret"))
        assertTrue(hasher.verify("new-secret", authRepo.findById(userId)!!.passwordHash))
        assertNull(codeRepo.latest(userId, "RESET_PASSWORD", onlyUnused = true))
    }

    @Test
    fun `unknown email gets the same reset response without a letter`() = runBlocking<Unit> {
        val sent = service.requestPasswordReset("nobody@example.com")
        assertTrue(sent.sent)
        assertEquals(600, sent.expiresInSeconds)
        assertTrue(mailer.lastTo.isEmpty())
    }

    private class FakeEmailSender : EmailSender {
        var failNext = false
        var lastTo = ""
        var lastSubject = ""
        var lastBody = ""

        override suspend fun send(to: String, subject: String, body: String) {
            if (failNext) {
                failNext = false
                throw IllegalStateException("simulated SMTP failure")
            }
            lastTo = to
            lastSubject = subject
            lastBody = body
        }
    }

    private class MutableClock(initial: Instant) : Clock() {
        private var now = initial
        fun advanceSeconds(seconds: Long) {
            now = now.plusSeconds(seconds)
        }

        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId): Clock = this
        override fun instant(): Instant = now
        override fun millis(): Long = now.toEpochMilli()
    }

}
