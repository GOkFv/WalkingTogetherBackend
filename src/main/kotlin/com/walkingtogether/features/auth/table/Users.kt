package com.walkingtogether.features.auth.table

import org.jetbrains.exposed.dao.id.LongIdTable
import org.jetbrains.exposed.sql.javatime.timestampWithTimeZone
import java.time.OffsetDateTime
import java.time.ZoneOffset

/**
 * `users` table mapping. The schema itself is owned by Flyway (V1/V2), not by Exposed.
 */
object Users : LongIdTable("users", "id") {
    val email = varchar("email", 255).uniqueIndex()
    val passwordHash = varchar("password_hash", 255)
    val username = varchar("username", 50)
    val emailVerified = bool("email_verified").default(false)
    val gender = varchar("gender", 16).nullable()
    val birthDay = short("birth_day").nullable()
    val birthMonth = short("birth_month").nullable()
    val birthYear = short("birth_year").nullable()
    val bio = varchar("bio", 300).nullable()
    val availabilityStatus = varchar("availability_status", 16).default("HIDDEN")
    val tokenVersion = integer("token_version").default(0)
    val friendCode = varchar("friend_code", 16).uniqueIndex()
    val regionId = varchar("region_id", 24).nullable()
    val createdAt = timestampWithTimeZone("created_at")
        .clientDefault { OffsetDateTime.now(ZoneOffset.UTC) }
    val updatedAt = timestampWithTimeZone("updated_at")
        .clientDefault { OffsetDateTime.now(ZoneOffset.UTC) }
}
