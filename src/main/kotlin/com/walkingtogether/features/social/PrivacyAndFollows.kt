package com.walkingtogether.features.social

import com.walkingtogether.core.http.NotFoundException
import com.walkingtogether.core.http.ValidationException
import com.walkingtogether.core.http.receiveJson
import com.walkingtogether.core.http.requirePathId
import com.walkingtogether.core.http.requireUserId
import com.walkingtogether.features.auth.AuthRepository
import com.walkingtogether.features.auth.ExposedAuthRepository
import com.walkingtogether.features.auth.table.Users
import com.walkingtogether.features.friends.ExposedFriendRepository
import com.walkingtogether.features.friends.FriendRepository
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.call
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import org.jetbrains.exposed.dao.id.EntityID
import org.jetbrains.exposed.sql.ReferenceOption
import org.jetbrains.exposed.sql.Table
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.deleteWhere
import org.jetbrains.exposed.sql.insert
import org.jetbrains.exposed.sql.insertIgnore
import org.jetbrains.exposed.sql.javatime.timestampWithTimeZone
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.transactions.transaction
import org.jetbrains.exposed.sql.update
import java.time.OffsetDateTime
import java.time.ZoneOffset

@Serializable
data class PrivacySettingsDto(
    val avatar: String = "EVERYONE",
    val bio: String = "FRIENDS",
    val gender: String = "FRIENDS",
    val age: String = "FRIENDS",
    val zodiac: String = "FRIENDS",
    val interests: String = "FRIENDS",
    val status: String = "FRIENDS",
    val friendsList: String = "ONLY_ME",
    val followingList: String = "ONLY_ME",
    val followersList: String = "ONLY_ME",
)

@Serializable
data class FollowStateResponse(val following: Boolean, val followersCount: Int)

@Serializable
data class HomeZoneDto(
    val enabled: Boolean = false,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val radiusMeters: Double = 200.0,
)

data class HomeZone(val latitude: Double, val longitude: Double, val radiusMeters: Double)

object UserFollowsTable : Table("user_follows") {
    val followerId = long("follower_id").references(Users.id, onDelete = ReferenceOption.CASCADE)
    val followeeId = long("followee_id").references(Users.id, onDelete = ReferenceOption.CASCADE)
    val createdAt = timestampWithTimeZone("created_at")
    override val primaryKey = PrimaryKey(followerId, followeeId)
}

object UserPrivacySettingsTable : Table("user_privacy_settings") {
    val userId = long("user_id").references(Users.id, onDelete = ReferenceOption.CASCADE)
    val avatar = varchar("avatar", 16)
    val bio = varchar("bio", 16)
    val gender = varchar("gender", 16)
    val age = varchar("age", 16)
    val zodiac = varchar("zodiac", 16)
    val interests = varchar("interests", 16)
    val status = varchar("status", 16)
    val friendsList = varchar("friends_list", 16)
    val followingList = varchar("following_list", 16)
    val followersList = varchar("followers_list", 16)
    val homeLatitude = double("home_latitude").nullable()
    val homeLongitude = double("home_longitude").nullable()
    val homeRadiusMeters = double("home_radius_meters")
    override val primaryKey = PrimaryKey(userId)
}

/** Audience checks. Self always sees own fields; EVERYONE = any authenticated viewer. */
object Audience {
    val VALUES = setOf("EVERYONE", "FRIENDS", "FOLLOWERS", "CLOSE", "ONLY_ME")

    fun allows(audience: String, isSelf: Boolean, isFriend: Boolean, viewerFollows: Boolean): Boolean {
        if (isSelf) return true
        return when (audience.uppercase()) {
            "EVERYONE" -> true
            "FRIENDS" -> isFriend
            "FOLLOWERS" -> viewerFollows
            "CLOSE" -> isFriend || viewerFollows
            else -> false
        }
    }
}

class SocialService(
    private val friendRepository: FriendRepository = ExposedFriendRepository(),
    private val authRepository: AuthRepository = ExposedAuthRepository(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    suspend fun isFollowing(viewerId: Long, targetId: Long): Boolean = withContext(ioDispatcher) {
        transaction {
            UserFollowsTable.selectAll().where {
                (UserFollowsTable.followerId eq viewerId) and (UserFollowsTable.followeeId eq targetId)
            }.any()
        }
    }

    private suspend fun counts(userId: Long): Pair<Int, Int> = withContext(ioDispatcher) {
        transaction {
            val followers = UserFollowsTable.selectAll().where { UserFollowsTable.followeeId eq userId }.count().toInt()
            val following = UserFollowsTable.selectAll().where { UserFollowsTable.followerId eq userId }.count().toInt()
            followers to following
        }
    }

    suspend fun countsFor(userId: Long): Pair<Int, Int> = counts(userId)

    suspend fun follow(followerId: Long, targetId: Long): FollowStateResponse = withContext(ioDispatcher) {
        if (followerId == targetId) throw ValidationException("Нельзя подписаться на себя")
        val target = authRepository.findById(targetId) ?: throw NotFoundException("Пользователь не найден")
        if (friendRepository.isBlockedBetween(followerId, targetId)) throw NotFoundException("Пользователь не найден")
        val now = OffsetDateTime.now(ZoneOffset.UTC)
        transaction {
            UserFollowsTable.insertIgnore {
                it[UserFollowsTable.followerId] = followerId
                it[UserFollowsTable.followeeId] = targetId
                it[UserFollowsTable.createdAt] = now
            }
        }
        FollowStateResponse(true, counts(target.id).first)
    }

    suspend fun unfollow(followerId: Long, targetId: Long): FollowStateResponse = withContext(ioDispatcher) {
        transaction {
            UserFollowsTable.deleteWhere {
                (UserFollowsTable.followerId eq followerId) and (UserFollowsTable.followeeId eq targetId)
            }
        }
        FollowStateResponse(false, counts(targetId).first)
    }

    suspend fun privacy(userId: Long): PrivacySettingsDto = withContext(ioDispatcher) {
        transaction {
            val row = UserPrivacySettingsTable.selectAll().where { UserPrivacySettingsTable.userId eq userId }.singleOrNull()
            if (row == null) PrivacySettingsDto() else PrivacySettingsDto(
                avatar = row[UserPrivacySettingsTable.avatar],
                bio = row[UserPrivacySettingsTable.bio],
                gender = row[UserPrivacySettingsTable.gender],
                age = row[UserPrivacySettingsTable.age],
                zodiac = row[UserPrivacySettingsTable.zodiac],
                interests = row[UserPrivacySettingsTable.interests],
                status = row[UserPrivacySettingsTable.status],
                friendsList = row[UserPrivacySettingsTable.friendsList],
                followingList = row[UserPrivacySettingsTable.followingList],
                followersList = row[UserPrivacySettingsTable.followersList],
            )
        }
    }

    suspend fun updatePrivacy(userId: Long, request: PrivacySettingsDto): PrivacySettingsDto = withContext(ioDispatcher) {
        val fields = mapOf(
            "avatar" to request.avatar, "bio" to request.bio, "gender" to request.gender,
            "age" to request.age, "zodiac" to request.zodiac, "interests" to request.interests,
            "status" to request.status, "friendsList" to request.friendsList,
            "followingList" to request.followingList, "followersList" to request.followersList,
        )
        for ((name, value) in fields) {
            if (value.uppercase() !in Audience.VALUES) throw ValidationException("Недопустимая аудитория для $name")
        }
        val clean = PrivacySettingsDto(
            avatar = request.avatar.uppercase(), bio = request.bio.uppercase(), gender = request.gender.uppercase(),
            age = request.age.uppercase(), zodiac = request.zodiac.uppercase(), interests = request.interests.uppercase(),
            status = request.status.uppercase(), friendsList = request.friendsList.uppercase(),
            followingList = request.followingList.uppercase(), followersList = request.followersList.uppercase(),
        )
        transaction {
            UserPrivacySettingsTable.insertIgnore {
                it[UserPrivacySettingsTable.userId] = userId
                it[avatar] = clean.avatar; it[bio] = clean.bio; it[gender] = clean.gender; it[age] = clean.age
                it[zodiac] = clean.zodiac; it[interests] = clean.interests; it[status] = clean.status
                it[friendsList] = clean.friendsList; it[followingList] = clean.followingList; it[followersList] = clean.followersList
            }
            UserPrivacySettingsTable.update({ UserPrivacySettingsTable.userId eq userId }) {
                it[avatar] = clean.avatar; it[bio] = clean.bio; it[gender] = clean.gender; it[age] = clean.age
                it[zodiac] = clean.zodiac; it[interests] = clean.interests; it[status] = clean.status
                it[friendsList] = clean.friendsList; it[followingList] = clean.followingList; it[followersList] = clean.followersList
            }
        }
        clean
    }

    suspend fun homeZone(userId: Long): HomeZone? = withContext(ioDispatcher) {
        transaction {
            UserPrivacySettingsTable.selectAll().where { UserPrivacySettingsTable.userId eq userId }
                .singleOrNull()?.let { row ->
                    val lat = row[UserPrivacySettingsTable.homeLatitude] ?: return@let null
                    val lon = row[UserPrivacySettingsTable.homeLongitude] ?: return@let null
                    HomeZone(lat, lon, row[UserPrivacySettingsTable.homeRadiusMeters])
                }
        }
    }

    suspend fun updateHomeZone(userId: Long, zone: HomeZoneDto): HomeZoneDto = withContext(ioDispatcher) {
        if (zone.enabled) {
            val lat = zone.latitude ?: throw ValidationException("Укажите широту дома")
            val lon = zone.longitude ?: throw ValidationException("Укажите долготу дома")
            if (lat !in -90.0..90.0 || lon !in -180.0..180.0) throw ValidationException("Некорректные координаты")
            if (zone.radiusMeters !in 50.0..5000.0) throw ValidationException("Радиус должен быть от 50 до 5000 метров")
        }
        transaction {
            UserPrivacySettingsTable.insertIgnore {
                it[UserPrivacySettingsTable.userId] = userId
                it[avatar] = "EVERYONE"; it[bio] = "FRIENDS"; it[gender] = "FRIENDS"; it[age] = "FRIENDS"
                it[zodiac] = "FRIENDS"; it[interests] = "FRIENDS"; it[status] = "FRIENDS"
                it[friendsList] = "ONLY_ME"; it[followingList] = "ONLY_ME"; it[followersList] = "ONLY_ME"
                it[homeRadiusMeters] = 200.0
            }
            UserPrivacySettingsTable.update({ UserPrivacySettingsTable.userId eq userId }) {
                it[homeLatitude] = if (zone.enabled) zone.latitude else null
                it[homeLongitude] = if (zone.enabled) zone.longitude else null
                it[homeRadiusMeters] = zone.radiusMeters
            }
        }
        zone.copy(enabled = zone.latitude != null && zone.longitude != null && zone.enabled)
    }
}

fun Route.socialRoutes(socialService: SocialService = SocialService()) {
    route("/profile/privacy") {
        get { call.respond(socialService.privacy(call.requireUserId())) }
        put {
            val request = call.receiveJson<PrivacySettingsDto>()
            call.respond(socialService.updatePrivacy(call.requireUserId(), request))
        }
    }
    route("/profile/privacy/home") {
        get {
            val zone = socialService.homeZone(call.requireUserId())
            call.respond(
                if (zone == null) HomeZoneDto(enabled = false)
                else HomeZoneDto(true, zone.latitude, zone.longitude, zone.radiusMeters)
            )
        }
        put {
            call.respond(socialService.updateHomeZone(call.requireUserId(), call.receiveJson<HomeZoneDto>()))
        }
    }
    post("/follows/{id}") {
        val targetId = call.requirePathId()
        call.respond(socialService.follow(call.requireUserId(), targetId))
    }
    delete("/follows/{id}") {
        val targetId = call.requirePathId()
        call.respond(HttpStatusCode.OK, socialService.unfollow(call.requireUserId(), targetId))
    }
}
