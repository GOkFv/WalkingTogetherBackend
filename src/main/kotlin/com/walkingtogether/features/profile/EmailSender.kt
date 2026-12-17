package com.walkingtogether.features.profile

import io.ktor.http.HttpStatusCode
import com.walkingtogether.core.http.ApiException
import jakarta.mail.Message
import jakarta.mail.Session
import jakarta.mail.Transport
import jakarta.mail.internet.InternetAddress
import jakarta.mail.internet.MimeMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Properties

data class MailConfig(
    val host: String,
    val port: Int,
    val username: String,
    val password: String,
    val from: String,
    val fromName: String,
) {
    companion object {
        /** Env is the only secret source; missing config simply disables the email routes at send time. */
        fun fromEnvironment(): MailConfig? {
            val host = System.getenv("MAIL_HOST")?.trim().orEmpty()
            val username = System.getenv("MAIL_USERNAME")?.trim().orEmpty()
            val password = System.getenv("MAIL_PASSWORD")?.trim().orEmpty()
            if (host.isBlank() || username.isBlank() || password.isBlank()) return null
            val port = System.getenv("MAIL_PORT")?.trim()?.toIntOrNull() ?: 465
            val from = System.getenv("MAIL_FROM")?.trim()?.takeIf { it.isNotBlank() } ?: username
            val fromName = System.getenv("MAIL_FROM_NAME")?.trim()?.takeIf { it.isNotBlank() } ?: "Walk Together"
            return MailConfig(host, port, username, password, from, fromName)
        }
    }
}

interface EmailSender {
    suspend fun send(to: String, subject: String, body: String)
}

class SmtpEmailSender(private val config: MailConfig) : EmailSender {

    override suspend fun send(to: String, subject: String, body: String) = withContext(Dispatchers.IO) {
        val properties = Properties().apply {
            put("mail.smtp.host", config.host)
            put("mail.smtp.port", config.port.toString())
            put("mail.smtp.auth", "true")
            if (config.port == 465) {
                put("mail.smtp.ssl.enable", "true")
            } else {
                put("mail.smtp.starttls.enable", "true")
                put("mail.smtp.starttls.required", "true")
            }
            put("mail.smtp.connectiontimeout", "15000")
            put("mail.smtp.timeout", "15000")
            put("mail.smtp.writetimeout", "15000")
        }
        val session = Session.getInstance(properties)
        val message = MimeMessage(session)
        message.setFrom(InternetAddress(config.from, config.fromName, "UTF-8"))
        message.setRecipients(Message.RecipientType.TO, InternetAddress.parse(to))
        message.setSubject(subject, "UTF-8")
        message.setText(body, "UTF-8")
        Transport.send(message, config.username, config.password)
    }
}

object UnavailableEmailSender : EmailSender {
    override suspend fun send(to: String, subject: String, body: String) {
        throw ApiException(
            HttpStatusCode.ServiceUnavailable,
            "email_delivery_unavailable",
            "Отправка писем не настроена на сервере"
        )
    }
}

fun defaultEmailSender(): EmailSender =
    MailConfig.fromEnvironment()?.let(::SmtpEmailSender) ?: UnavailableEmailSender
