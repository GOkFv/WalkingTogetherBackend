package com.walkingtogether.features.events

import com.walkingtogether.features.auth.table.Users
import org.jetbrains.exposed.dao.id.EntityID
import org.jetbrains.exposed.dao.id.LongIdTable
import org.jetbrains.exposed.sql.ReferenceOption
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.SqlExpressionBuilder.greaterEq
import org.jetbrains.exposed.sql.SqlExpressionBuilder.isNull
import org.jetbrains.exposed.sql.Table
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.deleteWhere
import org.jetbrains.exposed.sql.insertAndGetId
import org.jetbrains.exposed.sql.insertIgnore
import org.jetbrains.exposed.sql.or
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.transactions.transaction
import org.jetbrains.exposed.sql.update
import org.jetbrains.exposed.sql.javatime.timestampWithTimeZone
import java.time.OffsetDateTime

object EventsTable : LongIdTable("events", "id") {
    val creatorId = reference("creator_id", Users, onDelete = ReferenceOption.CASCADE)
    val title = varchar("title", 120)
    val description = varchar("description", 1000).nullable()
    val locationName = varchar("location_name", 200).nullable()
    val latitude = double("latitude").nullable()
    val longitude = double("longitude").nullable()
    val startsAt = timestampWithTimeZone("starts_at")
    val durationMinutes = integer("duration_minutes").default(120)
    val recurrence = varchar("recurrence", 16).default("NONE")
    val recurrenceUntil = timestampWithTimeZone("recurrence_until").nullable()
    val createdAt = timestampWithTimeZone("created_at")
    val updatedAt = timestampWithTimeZone("updated_at")
    val canceledAt = timestampWithTimeZone("canceled_at").nullable()
}

object EventParticipantsTable : Table("event_participants") {
    val eventId = reference("event_id", EventsTable, onDelete = ReferenceOption.CASCADE)
    val userId = reference("user_id", Users, onDelete = ReferenceOption.CASCADE)
    val joinedAt = timestampWithTimeZone("joined_at")
    override val primaryKey = PrimaryKey(eventId, userId)
}

data class EventRecord(
    val id: Long,
    val creatorId: Long,
    val title: String,
    val description: String?,
    val locationName: String?,
    val latitude: Double?,
    val longitude: Double?,
    val startsAt: OffsetDateTime,
    val durationMinutes: Int,
    val recurrence: String,
    val recurrenceUntil: OffsetDateTime?,
)

data class EventDetails(
    val record: EventRecord,
    val creatorName: String,
    val participantsCount: Int,
    val joined: Boolean,
)

interface EventRepository {
    suspend fun create(
        creatorId: Long,
        event: ValidatedEvent,
        now: OffsetDateTime,
    ): Long

    suspend fun listActive(viewerId: Long): List<EventDetails>
    suspend fun get(eventId: Long, viewerId: Long): EventDetails?
    suspend fun join(eventId: Long, userId: Long, now: OffsetDateTime): Boolean
    suspend fun leave(eventId: Long, userId: Long): Boolean
    suspend fun cancel(eventId: Long, creatorId: Long, now: OffsetDateTime): Boolean
    suspend fun countActiveByCreator(creatorId: Long, now: OffsetDateTime): Int
}

class ExposedEventRepository : EventRepository {

    override suspend fun create(
        creatorId: Long,
        event: ValidatedEvent,
        now: OffsetDateTime,
    ): Long = transaction {
        val id = EventsTable.insertAndGetId {
            it[EventsTable.creatorId] = EntityID(creatorId, Users)
            it[title] = event.title
            it[description] = event.description
            it[locationName] = event.locationName
            it[latitude] = event.latitude
            it[longitude] = event.longitude
            it[startsAt] = event.startsAt
            it[durationMinutes] = event.durationMinutes
            it[recurrence] = event.recurrence
            it[recurrenceUntil] = event.recurrenceUntil
            it[createdAt] = now
            it[updatedAt] = now
        }.value
        EventParticipantsTable.insertIgnore {
            it[EventParticipantsTable.eventId] = EntityID(id, EventsTable)
            it[userId] = EntityID(creatorId, Users)
            it[joinedAt] = now
        }
        id
    }

    override suspend fun listActive(viewerId: Long): List<EventDetails> = transaction {
        val rows = EventsTable.selectAll()
            .where { EventsTable.canceledAt.isNull() }
            .orderBy(EventsTable.startsAt)
            .toList()
        detailsFor(rows, viewerId)
    }

    override suspend fun get(eventId: Long, viewerId: Long): EventDetails? = transaction {
        val rows = EventsTable.selectAll()
            .where { (EventsTable.id eq eventId) and EventsTable.canceledAt.isNull() }
            .limit(1)
            .toList()
        detailsFor(rows, viewerId).singleOrNull()
    }

    override suspend fun join(eventId: Long, userId: Long, now: OffsetDateTime): Boolean = transaction {
        EventParticipantsTable.insertIgnore {
            it[EventParticipantsTable.eventId] = EntityID(eventId, EventsTable)
            it[EventParticipantsTable.userId] = EntityID(userId, Users)
            it[joinedAt] = now
        }.insertedCount > 0
    }

    override suspend fun leave(eventId: Long, userId: Long): Boolean = transaction {
        EventParticipantsTable.deleteWhere {
            (EventParticipantsTable.eventId eq EntityID(eventId, EventsTable)) and
                (EventParticipantsTable.userId eq EntityID(userId, Users))
        } > 0
    }

    override suspend fun cancel(eventId: Long, creatorId: Long, now: OffsetDateTime): Boolean = transaction {
        EventsTable.update({
            (EventsTable.id eq eventId) and
                (EventsTable.creatorId eq EntityID(creatorId, Users)) and
                EventsTable.canceledAt.isNull()
        }) {
            it[canceledAt] = now
        } > 0
    }

    override suspend fun countActiveByCreator(creatorId: Long, now: OffsetDateTime): Int = transaction {
        val recent = now.minusDays(1)
        EventsTable.selectAll()
            .where {
                (EventsTable.creatorId eq EntityID(creatorId, Users)) and
                    EventsTable.canceledAt.isNull() and
                    ((EventsTable.recurrence eq EventValidation.RECURRENCE_WEEKLY) or
                        (EventsTable.startsAt greaterEq recent))
            }
            .count()
            .toInt()
    }

    private fun detailsFor(
        rows: List<org.jetbrains.exposed.sql.ResultRow>,
        viewerId: Long,
    ): List<EventDetails> {
        if (rows.isEmpty()) return emptyList()
        val ids = rows.map { it[EventsTable.id].value }
        val creatorIds = rows.map { it[EventsTable.creatorId].value }.distinct()
        val names = Users.select(Users.id, Users.username)
            .where { Users.id inList creatorIds.map { EntityID(it, Users) } }
            .associate { it[Users.id].value to it[Users.username] }
        val participantRows = EventParticipantsTable.select(EventParticipantsTable.eventId, EventParticipantsTable.userId)
            .where { EventParticipantsTable.eventId inList ids.map { EntityID(it, EventsTable) } }
            .toList()
        val counts = participantRows.groupingBy { it[EventParticipantsTable.eventId].value }.eachCount()
        val joined = participantRows
            .filter { it[EventParticipantsTable.userId].value == viewerId }
            .map { it[EventParticipantsTable.eventId].value }
            .toSet()
        return rows.map { row ->
            val record = row.toRecord()
            EventDetails(
                record = record,
                creatorName = names[record.creatorId] ?: "Пользователь #${record.creatorId}",
                participantsCount = counts[record.id] ?: 0,
                joined = record.id in joined,
            )
        }
    }

    private fun org.jetbrains.exposed.sql.ResultRow.toRecord() = EventRecord(
        id = this[EventsTable.id].value,
        creatorId = this[EventsTable.creatorId].value,
        title = this[EventsTable.title],
        description = this[EventsTable.description],
        locationName = this[EventsTable.locationName],
        latitude = this[EventsTable.latitude],
        longitude = this[EventsTable.longitude],
        startsAt = this[EventsTable.startsAt],
        durationMinutes = this[EventsTable.durationMinutes],
        recurrence = this[EventsTable.recurrence],
        recurrenceUntil = this[EventsTable.recurrenceUntil],
    )
}
