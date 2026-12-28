package com.walkingtogether.features.routes

import com.walkingtogether.features.social.HomeZone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RouteHomeDistanceTest {

    @Test
    fun `home zone hides points but keeps the full route distance`() = runBlocking {
        val repository = InMemoryRouteRepository()
        val route = repository.create(
            1L,
            NewRoute(
                clientId = null,
                title = "Маршрут с домом",
                description = null,
                city = null,
                type = "walking",
                difficulty = "easy",
                startsAt = null,
                maxParticipants = 2,
                interests = null,
                points = listOf(
                    NewRoutePoint(0, 59.9300, 30.3400, "start"),
                    NewRoutePoint(1, 59.9343, 30.3400, "mid"),
                    NewRoutePoint(2, 59.9400, 30.3400, "finish"),
                ),
            )
        )
        val service = RouteService(
            repository,
            ioDispatcher = Dispatchers.Unconfined,
            homeZoneProvider = { HomeZone(59.9343, 30.3400, 200.0) },
        )

        val full = service.get(route.id, viewerId = 1L)
        val hidden = service.get(route.id, viewerId = 2L)

        assertEquals(3, full.points.size)
        assertTrue(hidden.points.size < full.points.size)
        assertTrue(full.distanceKm!! > 1.0)
        assertEquals(full.distanceKm!!, hidden.distanceKm!!, 0.000001)
    }
}
