package com.walkingtogether.features.profile

import com.walkingtogether.features.auth.table.Users
import org.jetbrains.exposed.sql.ResultRow
import org.jetbrains.exposed.sql.SortOrder
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.Table
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.deleteWhere
import org.jetbrains.exposed.sql.insert
import org.jetbrains.exposed.sql.javatime.timestampWithTimeZone
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.transactions.transaction
import org.jetbrains.exposed.sql.update
import java.time.OffsetDateTime
import java.time.ZoneOffset

/** Interests are a small normalized set, not a comma-separated blob. */
object UserInterestsTable : Table("user_interests") {
    val userId = long("user_id")
    val interest = varchar("interest", 64)
    override val primaryKey = PrimaryKey(userId, interest)
}

object UserAvatarsTable : Table("user_avatars") {
    val userId = long("user_id")
    val data = binary("data")
    val mimeType = varchar("mime_type", 64)
    val updatedAt = timestampWithTimeZone("updated_at")
    override val primaryKey = PrimaryKey(userId)
}

object UserSavedPlacesTable : Table("user_saved_places") {
    val userId = long("user_id")
    val placeId = varchar("place_id", 64)
    val savedAt = timestampWithTimeZone("saved_at")
    override val primaryKey = PrimaryKey(userId, placeId)
}

object UserSavedRoutesTable : Table("user_saved_routes") {
    val userId = long("user_id")
    val routeId = long("route_id")
    val savedAt = timestampWithTimeZone("saved_at")
    override val primaryKey = PrimaryKey(userId, routeId)
}

interface ProfileRepository {
    suspend fun getProfile(userId: Long): StoredProfile?

    /** Full profile update: optional columns are replaced with [value] (null clears a field). */
    suspend fun updateProfile(userId: Long, value: ValidatedProfileUpdate): StoredProfile?

    suspend fun getAvatar(userId: Long): StoredAvatar?

    /** Returns the new avatar version, or null when the user does not exist. */
    suspend fun saveAvatar(userId: Long, data: ByteArray, mimeType: String): OffsetDateTime?

    /** Used by the email confirmation flow; returns the updated profile or null if the user is gone. */
    suspend fun updateEmail(userId: Long, email: String, emailVerified: Boolean): StoredProfile?

    suspend fun updateStatus(userId: Long, status: String): Boolean

    suspend fun updateRegion(userId: Long, regionId: String): Boolean

    suspend fun savedPlaceIds(userId: Long): List<String>

    suspend fun addSavedPlace(userId: Long, placeId: String): Boolean

    suspend fun removeSavedPlace(userId: Long, placeId: String): Boolean

    suspend fun savedRouteIds(userId: Long): List<Long>

    suspend fun addSavedRoute(userId: Long, routeId: Long): Boolean

    suspend fun removeSavedRoute(userId: Long, routeId: Long): Boolean
}

class ExposedProfileRepository : ProfileRepository {

    override suspend fun updateRegion(userId: Long, regionId: String): Boolean = transaction {
        Users.update({ Users.id eq userId }) {
            it[Users.regionId] = regionId
            it[Users.updatedAt] = OffsetDateTime.now(ZoneOffset.UTC)
        } > 0
    }

    override suspend fun getProfile(userId: Long): StoredProfile? = transaction {
        val row = Users.selectAll()
            .where { Users.id eq userId }
            .limit(1)
            .singleOrNull()
            ?: return@transaction null
        row.toStoredProfile(loadInterests(userId), loadAvatarUpdatedAt(userId))
    }

    override suspend fun updateProfile(
        userId: Long,
        value: ValidatedProfileUpdate
    ): StoredProfile? = transaction {
        val changed = Users.update({ Users.id eq userId }) {
            it[Users.username] = value.username
            it[Users.gender] = value.gender
            it[Users.birthDay] = value.birthDay?.toShort()
            it[Users.birthMonth] = value.birthMonth?.toShort()
            it[Users.birthYear] = value.birthYear?.toShort()
            it[Users.bio] = value.bio
            value.status?.let { status -> it[Users.availabilityStatus] = status }
            it[Users.updatedAt] = OffsetDateTime.now(ZoneOffset.UTC)
        }
        if (changed == 0) return@transaction null

        UserInterestsTable.deleteWhere { UserInterestsTable.userId eq userId }
        for (interest in value.interests) {
            UserInterestsTable.insert {
                it[UserInterestsTable.userId] = userId
                it[UserInterestsTable.interest] = interest
            }
        }

        val row = Users.selectAll()
            .where { Users.id eq userId }
            .limit(1)
            .singleOrNull()
            ?: return@transaction null
        row.toStoredProfile(value.interests, loadAvatarUpdatedAt(userId))
    }

    override suspend fun getAvatar(userId: Long): StoredAvatar? = transaction {
        UserAvatarsTable.selectAll()
            .where { UserAvatarsTable.userId eq userId }
            .limit(1)
            .singleOrNull()
            ?.let { row ->
                StoredAvatar(
                    data = row[UserAvatarsTable.data],
                    mimeType = row[UserAvatarsTable.mimeType],
                    updatedAt = row[UserAvatarsTable.updatedAt],
                )
            }
    }

    override suspend fun saveAvatar(
        userId: Long,
        data: ByteArray,
        mimeType: String
    ): OffsetDateTime? = transaction {
        val userExists = Users.selectAll()
            .where { Users.id eq userId }
            .limit(1)
            .any()
        if (!userExists) return@transaction null

        val now = OffsetDateTime.now(ZoneOffset.UTC)
        val existing = UserAvatarsTable.selectAll()
            .where { UserAvatarsTable.userId eq userId }
            .limit(1)
            .any()
        if (existing) {
            UserAvatarsTable.update({ UserAvatarsTable.userId eq userId }) {
                it[UserAvatarsTable.data] = data
                it[UserAvatarsTable.mimeType] = mimeType
                it[UserAvatarsTable.updatedAt] = now
            }
        } else {
            UserAvatarsTable.insert {
                it[UserAvatarsTable.userId] = userId
                it[UserAvatarsTable.data] = data
                it[UserAvatarsTable.mimeType] = mimeType
                it[UserAvatarsTable.updatedAt] = now
            }
        }
        now
    }

    override suspend fun updateEmail(
        userId: Long,
        email: String,
        emailVerified: Boolean
    ): StoredProfile? = transaction {
        val changed = Users.update({ Users.id eq userId }) {
            it[Users.email] = email
            it[Users.emailVerified] = emailVerified
            it[Users.updatedAt] = OffsetDateTime.now(ZoneOffset.UTC)
        }
        if (changed == 0) return@transaction null
        val row = Users.selectAll()
            .where { Users.id eq userId }
            .limit(1)
            .singleOrNull()
            ?: return@transaction null
        row.toStoredProfile(loadInterests(userId), loadAvatarUpdatedAt(userId))
    }

    override suspend fun updateStatus(userId: Long, status: String): Boolean = transaction {
        Users.update({ Users.id eq userId }) {
            it[Users.availabilityStatus] = status
            it[Users.updatedAt] = OffsetDateTime.now(ZoneOffset.UTC)
        } > 0
    }

    override suspend fun savedPlaceIds(userId: Long): List<String> = transaction {
        UserSavedPlacesTable.selectAll()
            .where { UserSavedPlacesTable.userId eq userId }
            .orderBy(
                UserSavedPlacesTable.savedAt to SortOrder.DESC,
                UserSavedPlacesTable.placeId to SortOrder.ASC
            )
            .map { it[UserSavedPlacesTable.placeId] }
    }

    override suspend fun addSavedPlace(userId: Long, placeId: String): Boolean = transaction {
        val exists = UserSavedPlacesTable.selectAll().where {
            (UserSavedPlacesTable.userId eq userId) and (UserSavedPlacesTable.placeId eq placeId)
        }.any()
        if (!exists) {
            UserSavedPlacesTable.insert {
                it[UserSavedPlacesTable.userId] = userId
                it[UserSavedPlacesTable.placeId] = placeId
                it[UserSavedPlacesTable.savedAt] = OffsetDateTime.now(ZoneOffset.UTC)
            }
        }
        true
    }

    override suspend fun removeSavedPlace(userId: Long, placeId: String): Boolean = transaction {
        UserSavedPlacesTable.deleteWhere {
            (UserSavedPlacesTable.userId eq userId) and (UserSavedPlacesTable.placeId eq placeId)
        } > 0
    }

    override suspend fun savedRouteIds(userId: Long): List<Long> = transaction {
        UserSavedRoutesTable.selectAll()
            .where { UserSavedRoutesTable.userId eq userId }
            .orderBy(
                UserSavedRoutesTable.savedAt to SortOrder.DESC,
                UserSavedRoutesTable.routeId to SortOrder.ASC
            )
            .map { it[UserSavedRoutesTable.routeId] }
    }

    override suspend fun addSavedRoute(userId: Long, routeId: Long): Boolean = transaction {
        val exists = UserSavedRoutesTable.selectAll().where {
            (UserSavedRoutesTable.userId eq userId) and (UserSavedRoutesTable.routeId eq routeId)
        }.any()
        if (!exists) {
            UserSavedRoutesTable.insert {
                it[UserSavedRoutesTable.userId] = userId
                it[UserSavedRoutesTable.routeId] = routeId
                it[UserSavedRoutesTable.savedAt] = OffsetDateTime.now(ZoneOffset.UTC)
            }
        }
        true
    }

    override suspend fun removeSavedRoute(userId: Long, routeId: Long): Boolean = transaction {
        UserSavedRoutesTable.deleteWhere {
            (UserSavedRoutesTable.userId eq userId) and (UserSavedRoutesTable.routeId eq routeId)
        } > 0
    }

    private fun loadAvatarUpdatedAt(userId: Long): OffsetDateTime? =
        UserAvatarsTable.select(UserAvatarsTable.updatedAt)
            .where { UserAvatarsTable.userId eq userId }
            .limit(1)
            .singleOrNull()
            ?.get(UserAvatarsTable.updatedAt)

    private fun loadInterests(userId: Long): List<String> =
        UserInterestsTable.selectAll()
            .where { UserInterestsTable.userId eq userId }
            .map { it[UserInterestsTable.interest] }
            .sorted()

    private fun ResultRow.toStoredProfile(
        interests: List<String>,
        avatarUpdatedAt: OffsetDateTime?
    ): StoredProfile = StoredProfile(
        id = this[Users.id].value,
        email = this[Users.email],
        emailVerified = this[Users.emailVerified],
        username = this[Users.username],
        gender = this[Users.gender],
        birthDay = this[Users.birthDay]?.toInt(),
        birthMonth = this[Users.birthMonth]?.toInt(),
        birthYear = this[Users.birthYear]?.toInt(),
        bio = this[Users.bio],
        interests = interests,
        avatarUpdatedAt = avatarUpdatedAt,
        status = this[Users.availabilityStatus],
        friendCode = this[Users.friendCode],
        regionId = this[Users.regionId],
    )
}
