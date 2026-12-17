package com.walkingtogether.features.profile

import com.walkingtogether.core.http.ApiException
import com.walkingtogether.core.http.ConflictException
import com.walkingtogether.core.http.NotFoundException
import com.walkingtogether.core.http.UnauthorizedException
import com.walkingtogether.core.http.ValidationException
import com.walkingtogether.core.security.PasswordHasher
import com.walkingtogether.features.auth.AuthRepository
import com.walkingtogether.features.auth.AuthValidation
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Clock
import java.time.OffsetDateTime
import java.util.Base64

/**
 * Подтверждение текущей почты и смена почты по 6-значному коду.
 *
 * В БД хранится только `salt:sha256(salt + code)`; код живёт 10 минут,
 * повторная отправка — не чаще раза в минуту, не более 5 неверных попыток.
 * Смена почты дополнительно требует текущий пароль аккаунта.
 */
class EmailVerificationService(
    private val authRepository: AuthRepository,
    private val profileRepository: ProfileRepository,
    private val codeRepository: EmailCodeRepository,
    private val emailSender: EmailSender,
    private val passwordHasher: PasswordHasher = PasswordHasher(),
    private val clock: Clock = Clock.systemUTC(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val random: SecureRandom = SecureRandom(),
) {
    suspend fun requestVerifyCurrent(userId: Long): EmailCodeSentResponse = withContext(ioDispatcher) {
        val user = authRepository.findById(userId) ?: throw NotFoundException("User not found")
        if (user.emailVerified) {
            throw ConflictException("Email is already verified", "email_already_verified")
        }
        requestCode(userId, PURPOSE_VERIFY, null, user.email)
    }

    suspend fun confirmVerifyCurrent(userId: Long, request: ConfirmEmailCodeRequest) =
        withContext(ioDispatcher) {
            val user = authRepository.findById(userId) ?: throw NotFoundException("User not found")
            confirmCode(userId, PURPOSE_VERIFY, request.code)
            profileRepository.updateEmail(userId, user.email, true)
                ?: throw NotFoundException("Profile not found")
        }

    suspend fun requestChangeEmail(userId: Long, request: ChangeEmailRequest): EmailCodeSentResponse =
        withContext(ioDispatcher) {
            val user = authRepository.findById(userId) ?: throw NotFoundException("User not found")
            if (!passwordHasher.verify(request.password, user.passwordHash)) {
                throw UnauthorizedException("Invalid password", "invalid_password")
            }
            val newEmail = AuthValidation.normalizeEmail(request.newEmail)
            AuthValidation.validateEmail(newEmail)
            if (newEmail == user.email) {
                throw ValidationException("New email must differ from the current email")
            }
            if (authRepository.emailExists(newEmail)) {
                throw ConflictException("Email is already registered", "email_already_exists")
            }
            requestCode(userId, PURPOSE_CHANGE, newEmail, newEmail)
        }

    suspend fun confirmChangeEmail(userId: Long, request: ConfirmEmailCodeRequest) =
        withContext(ioDispatcher) {
            val user = authRepository.findById(userId) ?: throw NotFoundException("User not found")
            val record = confirmCode(userId, PURPOSE_CHANGE, request.code)
            val newEmail = record.newEmail?.takeIf { it.isNotBlank() }
                ?: throw ValidationException("Email change request is invalid")
            if (newEmail != user.email && authRepository.emailExists(newEmail)) {
                throw ConflictException("Email is already registered", "email_already_exists")
            }
            profileRepository.updateEmail(userId, newEmail, true)
                ?: throw NotFoundException("Profile not found")
        }

    /** Always returns the same `sent` shape for existing and unknown addresses (no email enumeration). */
    suspend fun requestPasswordReset(emailRaw: String): EmailCodeSentResponse =
        withContext(ioDispatcher) {
            val email = AuthValidation.normalizeEmail(emailRaw)
            AuthValidation.validateEmail(email)
            val user = authRepository.findByEmail(email)
            if (user == null) {
                return@withContext EmailCodeSentResponse(
                    sent = true,
                    expiresInSeconds = CODE_TTL_SECONDS,
                    resendAfterSeconds = RESEND_AFTER_SECONDS,
                )
            }
            requestCode(user.id, PURPOSE_RESET, user.email, email)
        }

    suspend fun confirmPasswordReset(request: ResetPasswordRequest) = withContext(ioDispatcher) {
        val email = AuthValidation.normalizeEmail(request.email)
        AuthValidation.validateEmail(email)
        val user = authRepository.findByEmail(email)
            ?: throw ValidationException("Неверный код или почта")
        if (request.newPassword.length < AuthValidation.MIN_PASSWORD_LENGTH) {
            throw ValidationException("Пароль должен быть не короче ${AuthValidation.MIN_PASSWORD_LENGTH} символов")
        }
        if (request.newPassword.toByteArray(Charsets.UTF_8).size > AuthValidation.MAX_PASSWORD_BYTES) {
            throw ValidationException("Пароль слишком длинный")
        }
        confirmCode(user.id, PURPOSE_RESET, request.code)
        val hash = passwordHasher.hash(request.newPassword)
        authRepository.updatePassword(user.id, hash)
            || throw NotFoundException("User not found")
    }

    private suspend fun requestCode(
        userId: Long,
        purpose: String,
        newEmail: String?,
        recipient: String
    ): EmailCodeSentResponse {
        val now = OffsetDateTime.now(clock)
        val latest = codeRepository.latest(userId, purpose, onlyUnused = false)
        if (latest != null && latest.createdAt.plusSeconds(RESEND_AFTER_SECONDS.toLong()).isAfter(now)) {
            throw ConflictException(
                "Please wait before requesting another code",
                "email_code_too_soon"
            )
        }

        val code = random.nextInt(1_000_000).toString().padStart(6, '0')
        val hash = hashCodeWithSalt(code)
        val recordId = codeRepository.insertCode(
            userId = userId,
            purpose = purpose,
            newEmail = newEmail,
            codeHash = hash,
            expiresAt = now.plusSeconds(CODE_TTL_SECONDS.toLong()),
            createdAt = now,
        )
        val subject = when (purpose) {
            PURPOSE_CHANGE -> "Смена почты в Walk Together"
            PURPOSE_RESET -> "Сброс пароля в Walk Together"
            else -> "Подтверждение почты в Walk Together"
        }
        val text = buildString {
            append("Здравствуйте!\n\n")
            when (purpose) {
                PURPOSE_CHANGE -> {
                    append("Вы запросили смену почты в Walk Together.\n")
                    append("Код подтверждения для нового адреса: ")
                }
                PURPOSE_RESET -> {
                    append("Вы запросили сброс пароля в Walk Together.\n")
                    append("Код для сброса пароля: ")
                }
                else -> append("Код подтверждения вашей почты в Walk Together: ")
            }
            append(code)
            append("\n\nКод действует 10 минут. Если вы не запрашивали это действие, просто проигнорируйте письмо.\n")
        }
        try {
            emailSender.send(recipient, subject, text)
        } catch (e: CancellationException) {
            codeRepository.delete(recordId)
            throw e
        } catch (_: Exception) {
            codeRepository.delete(recordId)
            throw ApiException(
                HttpStatusCode.ServiceUnavailable,
                "email_delivery_unavailable",
                "Не удалось отправить письмо. Попробуйте ещё раз позже."
            )
        }
        return EmailCodeSentResponse(
            sent = true,
            expiresInSeconds = CODE_TTL_SECONDS,
            resendAfterSeconds = RESEND_AFTER_SECONDS,
        )
    }

    private suspend fun confirmCode(userId: Long, purpose: String, rawCode: String): EmailCodeRecord {
        val code = rawCode.trim()
        if (!CODE_REGEX.matches(code)) {
            throw ValidationException("Код должен состоять из 6 цифр")
        }
        val record = codeRepository.latest(userId, purpose, onlyUnused = true)
            ?: throw ValidationException("Код не найден или уже использован")
        val now = OffsetDateTime.now(clock)
        if (!now.isBefore(record.expiresAt)) {
            throw ValidationException("Срок действия кода истёк. Запросите новый код.")
        }
        if (record.attempts >= MAX_ATTEMPTS) {
            throw ValidationException("Слишком много попыток. Запросите новый код.")
        }
        if (!matchesHash(code, record.codeHash)) {
            codeRepository.incrementAttempts(record.id)
            throw ValidationException("Неверный код из письма")
        }
        if (!codeRepository.markUsed(record.id, now)) {
            throw ValidationException("Код уже использован. Запросите новый код.")
        }
        return record
    }

    private fun hashCodeWithSalt(code: String): String {
        val saltBytes = ByteArray(16)
        random.nextBytes(saltBytes)
        val salt = Base64.getEncoder().encodeToString(saltBytes)
        return "$salt:${sha256Base64(saltBytes + code.toByteArray(Charsets.UTF_8))}"
    }

    private fun matchesHash(code: String, stored: String): Boolean {
        val split = stored.split(':', limit = 2)
        if (split.size != 2) return false
        val salt = runCatching { Base64.getDecoder().decode(split[0]) }.getOrNull() ?: return false
        val expected = split[1].toByteArray(Charsets.UTF_8)
        val actual = sha256Base64(salt + code.toByteArray(Charsets.UTF_8)).toByteArray(Charsets.UTF_8)
        return MessageDigest.isEqual(expected, actual)
    }

    private fun sha256Base64(bytes: ByteArray): String =
        Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(bytes))

    companion object {
        const val CODE_TTL_SECONDS = 600
        const val RESEND_AFTER_SECONDS = 60
        const val MAX_ATTEMPTS = 5
        private const val PURPOSE_VERIFY = "VERIFY_CURRENT"
        private const val PURPOSE_CHANGE = "CHANGE_EMAIL"
        private const val PURPOSE_RESET = "RESET_PASSWORD"
        private val CODE_REGEX = Regex("^\\d{6}$")
    }
}
