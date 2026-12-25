package com.walkingtogether.features.profile

import com.walkingtogether.features.auth.table.Users
import com.walkingtogether.features.participants.table.WalkParticipantsTable
import com.walkingtogether.features.routes.table.RoutesTable
import com.walkingtogether.features.walks.table.WalksTable
import com.walkingtogether.features.walks.table.WalkTrackPointsTable
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import org.jetbrains.exposed.dao.id.EntityID
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.SqlExpressionBuilder.inList
import org.jetbrains.exposed.sql.transactions.transaction
import java.time.Duration
import java.time.OffsetDateTime
import kotlin.math.roundToInt

@Serializable
data class AchievementDto(
    val id: String,
    val title: String,
    val description: String,
    val unlocked: Boolean,
    val progressCurrent: Int,
    val progressTarget: Int,
)

@Serializable
data class ProfileStatsResponse(
    val totalWalks: Int,
    val totalDistanceKm: Double,
    val totalDurationMinutes: Long,
    val avgSpeedKmh: Double? = null,
    val routesCreated: Int,
    val routesJoined: Int,
    val favoritePlaces: Int,
    val achievements: List<AchievementDto> = emptyList(),
)

/** Агрегация статистики профиля по уже существующим таблицам; отдельной миграции не требует. */
class ProfileStatsService(
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    suspend fun getStats(userId: Long): ProfileStatsResponse = withContext(ioDispatcher) {
        transaction {
            val userRef = EntityID(userId, Users)
            val walks = WalksTable.select(
                WalksTable.id,
                WalksTable.distanceKm,
                WalksTable.startedAt,
                WalksTable.finishedAt,
            ).where {
                (WalksTable.userId eq userRef) and
                    (WalksTable.deletedAt.isNull()) and
                    (WalksTable.status eq "FINISHED")
            }.map { row ->
                WalkForStats(
                    id = row[WalksTable.id].value,
                    distanceKm = row[WalksTable.distanceKm],
                    startedAt = row[WalksTable.startedAt],
                    finishedAt = row[WalksTable.finishedAt],
                )
            }

            // Offline walks are synced later: started_at/finished_at then describe the
            // upload time, while the GPS points kept the real recording timestamps.
            // Prefer the track's first/last recordedAt when it has a positive span.
            val pointRanges = if (walks.isEmpty()) emptyMap() else {
                WalkTrackPointsTable
                    .select(WalkTrackPointsTable.walkId, WalkTrackPointsTable.recordedAt)
                    .where {
                        WalkTrackPointsTable.walkId inList
                            walks.map { EntityID(it.id, WalksTable) }
                    }
                    .groupBy { row -> row[WalkTrackPointsTable.walkId].value }
                    .mapValues { (_, rows) ->
                        val times = rows.map { row -> row[WalkTrackPointsTable.recordedAt] }
                        times.min() to times.max()
                    }
            }
            val walkDurations = walks.map { walk ->
                val range = pointRanges[walk.id]
                val trackMinutes = range?.let {
                    Duration.between(it.first, it.second).toMinutes().coerceAtLeast(0L)
                } ?: 0L
                val legacyMinutes = if (walk.finishedAt != null) {
                    Duration.between(walk.startedAt, walk.finishedAt).toMinutes().coerceAtLeast(0L)
                } else 0L
                walk.distanceKm to if (trackMinutes > 0L) trackMinutes else legacyMinutes
            }

            val totalDistance = walkDurations.sumOf { it.first }
            val totalMinutes = walkDurations.sumOf { it.second }
            val avgSpeed = if (totalMinutes > 0) {
                (totalDistance / (totalMinutes / 60.0) * 10.0).roundToInt() / 10.0
            } else null
            val routesCreated = RoutesTable.selectAll().where {
                (RoutesTable.creatorId eq userRef) and RoutesTable.deletedAt.isNull()
            }.count().toInt()
            val routesJoined = WalkParticipantsTable.selectAll().where {
                WalkParticipantsTable.userId eq userRef
            }.count().toInt()
            val favoritePlaces = UserSavedPlacesTable.selectAll().where {
                UserSavedPlacesTable.userId eq userId
            }.count().toInt()

            ProfileStatsResponse(
                totalWalks = walks.size,
                totalDistanceKm = (totalDistance * 100.0).roundToInt() / 100.0,
                totalDurationMinutes = totalMinutes,
                avgSpeedKmh = avgSpeed,
                routesCreated = routesCreated,
                routesJoined = routesJoined,
                favoritePlaces = favoritePlaces,
                achievements = buildAchievements(
                    totalWalks = walks.size,
                    totalDistanceKm = totalDistance,
                    routesCreated = routesCreated,
                    routesJoined = routesJoined,
                    favoritePlaces = favoritePlaces,
                ),
            )
        }
    }

    private data class WalkForStats(
        val id: Long,
        val distanceKm: Double,
        val startedAt: OffsetDateTime,
        val finishedAt: OffsetDateTime?,
    )

    private fun buildAchievements(
        totalWalks: Int,
        totalDistanceKm: Double,
        routesCreated: Int,
        routesJoined: Int,
        favoritePlaces: Int,
    ): List<AchievementDto> = listOf(
        countAchievement("FIRST_WALK", "Первый шаг", "Завершите первую прогулку", totalWalks, 1),
        countAchievement("WALKS_5", "Пять прогулок", "Завершите 5 прогулок", totalWalks, 5),
        countAchievement("WALKS_10", "Десять прогулок", "Завершите 10 прогулок", totalWalks, 10),
        countAchievement("WALKS_50", "Пятьдесят прогулок", "Завершите 50 прогулок", totalWalks, 50),
        countAchievement("KM_10", "10 километров", "Пройдите 10 км", totalDistanceKm.toInt(), 10),
        countAchievement("KM_100", "100 километров", "Пройдите 100 км", totalDistanceKm.toInt(), 100),
        countAchievement("FIRST_ROUTE", "Организатор", "Создайте первый маршрут", routesCreated, 1),
        countAchievement("ROUTES_5", "Пять маршрутов", "Создайте 5 маршрутов", routesCreated, 5),
        countAchievement("SOCIAL_1", "Первый попутчик", "Вступите в чужой маршрут", routesJoined, 1),
        countAchievement("FAVORITES_5", "Коллекционер", "Сохраните 5 мест в избранное", favoritePlaces, 5),
    )

    private fun countAchievement(
        id: String,
        title: String,
        description: String,
        current: Int,
        target: Int,
    ) = AchievementDto(
        id = id,
        title = title,
        description = description,
        unlocked = current >= target,
        progressCurrent = current.coerceAtMost(target),
        progressTarget = target,
    )
}
