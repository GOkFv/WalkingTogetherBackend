package com.walkingtogether.features.routes

import com.walkingtogether.core.http.Pagination
import com.walkingtogether.core.http.ApiException
import com.walkingtogether.core.http.intQuery
import com.walkingtogether.core.http.receiveJson
import com.walkingtogether.core.http.requirePathId
import com.walkingtogether.core.http.requireUserId
import com.walkingtogether.core.http.ValidationException
import com.walkingtogether.core.validation.InputValidation
import com.walkingtogether.features.routes.models.CreateRouteRequest
import com.walkingtogether.features.routes.models.RoutePreviewRequest
import com.walkingtogether.features.routes.models.ReplaceRoutePointsRequest
import com.walkingtogether.features.routes.models.UpdateRouteRequest
import com.walkingtogether.features.notifications.NotificationType
import com.walkingtogether.features.push.ChatPushNotifier
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.call
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route

/**
 * `/api/v1/routes` endpoints. The caller (`configureRouting`) wraps them in
 * `authenticate("auth-jwt")`, so every handler has a [com.walkingtogether.core.http.requireUserId].
 */
fun Route.routeRoutes(
    routeService: RouteService,
    footRouteService: OsrmFootRouteService? = null,
    liveLocationService: RouteLiveLocationService? = null,
    chatPushNotifier: ChatPushNotifier? = null,
) {
    route("/routes") {

        post("/preview") {
            call.requireUserId()
            val request = call.receiveJson<RoutePreviewRequest>()
            val service = footRouteService ?: throw ApiException(
                HttpStatusCode.ServiceUnavailable,
                "route_preview_unavailable",
                "Построение пешего маршрута временно недоступно",
            )
            call.respond(service.preview(request))
        }

        post {
            val userId = call.requireUserId()
            val request = call.receiveJson<CreateRouteRequest>()
            call.respond(HttpStatusCode.Created, routeService.create(userId, request))
        }

        get {
            val filter = RouteFilter(
                limit = call.intQuery("limit", Pagination.DEFAULT_LIMIT, 1, Pagination.MAX_LIMIT),
                offset = call.intQuery("offset", 0, 0, Pagination.MAX_OFFSET),
                city = call.request.queryParameters["city"],
                type = call.request.queryParameters["type"],
                difficulty = call.request.queryParameters["difficulty"],
                query = call.request.queryParameters["q"],
                startsFrom = call.request.queryParameters["from"]?.trim()?.takeIf { it.isNotEmpty() }
                    ?.let { InputValidation.dateTime(it, "from") },
                startsBefore = call.request.queryParameters["to"]?.trim()?.takeIf { it.isNotEmpty() }
                    ?.let { InputValidation.dateTime(it, "to") },
                nearLat = call.optionalDoubleQuery("nearLat"),
                nearLng = call.optionalDoubleQuery("nearLng"),
                radiusKm = call.optionalDoubleQuery("radiusKm"),
            )
            call.respond(routeService.list(filter, call.requireUserId()))
        }

        get("/{id}") {
            call.respond(routeService.get(call.requirePathId(), call.requireUserId()))
        }

        put("/{id}") {
            val userId = call.requireUserId()
            val id = call.requirePathId()
            val request = call.receiveJson<UpdateRouteRequest>()
            val updated = routeService.update(userId, id, request)
            chatPushNotifier?.dispatchRouteEvent(
                routeId = id,
                actorId = userId,
                title = "Маршрут изменён",
                body = "Детали маршрута обновлены",
                type = NotificationType.ROUTE_UPDATED,
            )
            call.respond(updated)
        }

        put("/{id}/points") {
            val userId = call.requireUserId()
            val id = call.requirePathId()
            val request = call.receiveJson<ReplaceRoutePointsRequest>()
            val updated = routeService.replacePoints(userId, id, request)
            chatPushNotifier?.dispatchRouteEvent(
                routeId = id,
                actorId = userId,
                title = "Маршрут изменён",
                body = "Точки маршрута обновлены",
                type = NotificationType.ROUTE_UPDATED,
            )
            call.respond(updated)
        }

        post("/{id}/finish") {
            val userId = call.requireUserId()
            val id = call.requirePathId()
            call.respond(routeService.finish(userId, id))
        }

        put("/{id}/location") {
            val service = liveLocationService
                ?: throw ApiException(HttpStatusCode.ServiceUnavailable, "location_unavailable", "Геолокация недоступна")
            val request = call.receiveJson<UpdateRouteLocationRequest>()
            service.update(call.requireUserId(), call.requirePathId(), request)
            call.respond(HttpStatusCode.NoContent)
        }

        get("/{id}/locations") {
            val service = liveLocationService
                ?: throw ApiException(HttpStatusCode.ServiceUnavailable, "location_unavailable", "Геолокация недоступна")
            call.respond(service.list(call.requireUserId(), call.requirePathId()))
        }

        delete("/{id}") {
            val userId = call.requireUserId()
            val id = call.requirePathId()
            // Resolve the audience/title before the soft delete: the chat
            // repository excludes deleted routes from both lookups.
            val audience = chatPushNotifier?.routeAudienceFor(id)
            val routeTitle = chatPushNotifier?.routeTitleFor(id)
            routeService.delete(userId, id)
            chatPushNotifier?.dispatchRouteEvent(
                routeId = id,
                actorId = userId,
                title = "Маршрут отменён",
                body = "Маршрут отменён",
                recipientIds = audience?.minus(userId),
                routeTitleOverride = routeTitle,
                type = NotificationType.ROUTE_CANCELLED,
            )
            call.respond(HttpStatusCode.NoContent)
        }
    }
}

private fun io.ktor.server.application.ApplicationCall.optionalDoubleQuery(name: String): Double? {
    val raw = request.queryParameters[name]?.trim()
    if (raw.isNullOrEmpty()) return null
    return raw.toDoubleOrNull() ?: throw ValidationException("$name must be a number")
}
