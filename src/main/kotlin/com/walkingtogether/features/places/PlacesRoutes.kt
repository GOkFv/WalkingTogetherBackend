package com.walkingtogether.features.places

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.call
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.route

/** `/api/v1/places/feed` — editorial places feed (JWT-protected, wired in Routing). */
fun Route.placesRoutes() {
    route("/places") {
        get("/feed") {
            val region = call.request.queryParameters["region"]
            val feed = PlacesContent.feedFor(region)
            if (feed == null) {
                call.respondText(
                    """{"error":"places_not_available","message":"В вашем регионе пока нет мест. Материалы уже готовятся."}""",
                    ContentType.Application.Json,
                    HttpStatusCode.NotFound,
                )
            } else {
                call.respond(feed)
            }
        }
    }
}

/**
 * Public, read-only images for the feed. The names are restricted to the
 * generated slugs in `place_images`; no filesystem path is accepted from the URL.
 * Registered outside the JWT block so Coil can load covers without an extra header.
 */
fun Route.placeImageRoutes() {
    get("/place-images/{name}") {
        val name = call.parameters["name"].orEmpty()
        val bytes = PlacesContent.placeImage(name)
        if (bytes == null) {
            call.respond(HttpStatusCode.NotFound)
        } else {
            call.respondBytes(bytes, ContentType.Image.JPEG)
        }
    }
}
