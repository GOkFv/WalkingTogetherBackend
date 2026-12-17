package com.walkingtogether.features.places

import com.walkingtogether.features.array
import com.walkingtogether.features.bearer
import com.walkingtogether.features.decimal
import com.walkingtogether.features.domainJwtService
import com.walkingtogether.features.installDomainApp
import com.walkingtogether.features.jsonOf
import com.walkingtogether.features.number
import com.walkingtogether.features.obj
import com.walkingtogether.features.routes.InMemoryRouteRepository
import com.walkingtogether.features.text
import com.walkingtogether.features.walks.InMemoryWalkRepository
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.client.statement.readBytes
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PlacesApiTest {

    private val jwtService = domainJwtService()
    private val aliceToken = jwtService.generateToken(1L)

    private fun io.ktor.server.testing.ApplicationTestBuilder.installApp() =
        installDomainApp(
            jwtService,
            InMemoryRouteRepository(usernames = mapOf(1L to "alice")),
            InMemoryWalkRepository(),
        )

    @Test
    fun `places feed requires a valid token`() = testApplication {
        installApp()

        val response = client.get("/api/v1/places/feed")

        assertEquals(HttpStatusCode.Unauthorized, response.status)
    }

    @Test
    fun `places feed contains a consistent SPb seed with photos and routes`() = testApplication {
        installApp()

        val response = client.get("/api/v1/places/feed") { bearer(aliceToken) }
        assertEquals(HttpStatusCode.OK, response.status, response.bodyAsText())
        val json = jsonOf(response.bodyAsText())
        assertEquals("Санкт-Петербург", json.text("city"))
        assertTrue(json.text("updatedAt").isNotBlank())

        val places = json.array("places")
        val routes = json.array("routes")
        val collections = json.array("meetingCollections")
        assertTrue(places.size >= 40, "places=${places.size}")
        assertTrue(routes.size >= 5)
        assertTrue(collections.size >= 5)

        val ids = places.map { it.jsonObject.text("id") }
        assertEquals(ids.size, ids.toSet().size, "duplicate place ids")
        val byId = places.associateBy { it.jsonObject.text("id") }
        val attractionCount = places.count { it.jsonObject.text("category") == "ATTRACTION" }
        val interestingCount = places.count { it.jsonObject.text("category") == "INTERESTING" }
        assertTrue(attractionCount >= 20, "attractions=$attractionCount")
        assertTrue(interestingCount >= 15, "interesting=$interestingCount")

        for (place in places) {
            val p = place.jsonObject
            val id = p.text("id")
            assertTrue(p.text("title").isNotBlank(), id)
            assertTrue(p.text("subtitle").isNotBlank(), id)
            assertTrue(p.text("description").isNotBlank(), id)
            assertTrue(p.decimal("latitude") in 59.5..60.3, "$id latitude")
            assertTrue(p.decimal("longitude") in 29.0..30.9, "$id longitude")
            assertTrue(p.text("category") == "ATTRACTION" || p.text("category") == "INTERESTING", id)
            if (p.containsKey("photo")) {
                val photo = p.obj("photo")
                assertTrue(photo.text("url").startsWith("/place-images/"), id)
                assertTrue(photo.text("author").isNotBlank(), "$id photo author")
                assertTrue(photo.text("license").isNotBlank(), "$id photo license")
                assertTrue(photo.containsKey("licenseUrl"), "$id licenseUrl")
                assertTrue(photo.containsKey("sourceUrl"), "$id photo source")
            }
        }

        val routesIds = routes.map { it.jsonObject.text("id") }
        assertEquals(routesIds.size, routesIds.toSet().size)
        for (route in routes) {
            val r = route.jsonObject
            val stops = r.array("stopPlaceIds")
            assertTrue(stops.size >= 2, r.text("id"))
            for (stop in stops) {
                assertTrue(byId.containsKey(stop.jsonPrimitive.content), "${r.text("id")} -> $stop")
            }
            assertTrue(r.decimal("distanceKm") > 0.0)
            assertTrue(r.number("durationMinutes") > 0L)
        }
        val collectionIds = collections.map { it.jsonObject.text("id") }
        assertEquals(collectionIds.size, collectionIds.toSet().size)
        for (collection in collections) {
            val c = collection.jsonObject
            val linked = c.array("placeIds")
            assertTrue(linked.size >= 3, c.text("id"))
            for (pid in linked) {
                assertTrue(byId.containsKey(pid.jsonPrimitive.content), "${c.text("id")} -> $pid")
            }
            assertTrue(c.text("tip").isNotBlank())
            assertTrue(c.text("emoji").isNotBlank())
        }

        val winterPalace = byId.getValue("winter-palace").jsonObject
        assertEquals("ATTRACTION", winterPalace.text("category"))
        val photo = winterPalace.obj("photo")
        assertTrue(photo.text("url") == "/place-images/winter-palace.jpg")
        assertTrue(photo.text("license").startsWith("CC BY-SA"))
    }

    @Test
    fun `feed images are public jpeg resources and invalid names are rejected`() = testApplication {
        installApp()

        val image = client.get("/place-images/winter-palace.jpg")
        assertEquals(HttpStatusCode.OK, image.status)
        assertEquals("image/jpeg", image.headers["Content-Type"]?.substringBefore(';'))
        assertTrue(image.readBytes().size > 10_000)
        assertEquals(HttpStatusCode.NotFound, client.get("/place-images/no-such-file.jpg").status)
        assertEquals(HttpStatusCode.NotFound, client.get("/place-images/feed.json").status)
    }

    @Test
    fun `resource helper never accepts paths or foreign names`() {
        assertTrue(PlacesContent.placeImage("../places/feed.json") == null)
        assertTrue(PlacesContent.placeImage("feed.json") == null)
        assertTrue(PlacesContent.placeImage("winter-palace.jpg") != null)
    }
}
