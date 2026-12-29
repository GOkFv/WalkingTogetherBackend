package com.walkingtogether.features.invites

import com.walkingtogether.features.bearer
import com.walkingtogether.features.domainJwtService
import com.walkingtogether.features.installDomainApp
import com.walkingtogether.features.jsonOf
import com.walkingtogether.features.participants.InMemoryParticipantRepository
import com.walkingtogether.features.routes.InMemoryRouteRepository
import com.walkingtogether.features.routes.models.CreateRouteRequest
import com.walkingtogether.features.text
import com.walkingtogether.features.walks.InMemoryWalkRepository
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Public short invite landing page `GET /i/{code}` (outside JWT) and the
 * unchanged authenticated invite preview endpoint.
 */
class InviteLandingPageTest {

    private val jwtService = domainJwtService()
    private val aliceToken = jwtService.generateToken(1L)
    private val bobToken = jwtService.generateToken(2L)

    private val usernames = mapOf(1L to "alice & <b>", 2L to "bob")
    private val routeRepository = InMemoryRouteRepository(usernames = usernames)
    private val walkRepository = InMemoryWalkRepository()
    private val participantRepository = InMemoryParticipantRepository(routeRepository, usernames)
    private val inviteRepository = InMemoryInviteRepository(routeRepository, participantRepository)

    private fun ApplicationTestBuilder.installApp() = installDomainApp(
        jwtService,
        routeRepository,
        walkRepository,
        participantRepository = participantRepository,
        inviteRepository = inviteRepository,
    )

    private suspend fun HttpClient.createInvite(
        title: String = "Весенняя прогулка",
        inviteBody: String = "{}",
    ): String {
        val route = post("/api/v1/routes") {
            bearer(aliceToken)
            contentType(ContentType.Application.Json)
            setBody(Json.encodeToString(CreateRouteRequest.serializer(), CreateRouteRequest(title = title)))
        }
        assertEquals(HttpStatusCode.Created, route.status, route.bodyAsText())
        val routeId = jsonOf(route.bodyAsText())["id"].toString().toLong()
        val invite = post("/api/v1/routes/$routeId/invites") {
            bearer(aliceToken)
            contentType(ContentType.Application.Json)
            setBody(inviteBody)
        }
        assertEquals(HttpStatusCode.Created, invite.status, invite.bodyAsText())
        return jsonOf(invite.bodyAsText()).text("code")
    }

    private fun HttpResponse.htmlContentType(): String = headers[HttpHeaders.ContentType].orEmpty().lowercase()

    @Test
    fun `valid invite renders an escaped landing page with deep link, code and hint`() = testApplication {
        installApp()
        val nastyTitle = """<script>alert("x")</script> & "кавычки" 'тест'"""
        val code = client.createInvite(title = nastyTitle)

        // No Authorization header: the landing page is public.
        val page = client.get("/i/$code")
        assertEquals(HttpStatusCode.OK, page.status, page.bodyAsText())
        val contentType = page.htmlContentType()
        assertTrue(contentType.startsWith("text/html"), "content-type: $contentType")
        assertTrue(contentType.contains("utf-8"), "charset: $contentType")

        val html = page.bodyAsText()
        assertTrue(html.contains("<!DOCTYPE html>"), "html document")
        assertTrue(html.contains("walktogether://invite/$code"), "deep link missing")
        assertTrue(html.contains("Открыть в Walk Together"), "primary button missing")
        assertTrue(
            html.contains("Люди → Найти спутников → Ввести код"),
            "manual code hint missing",
        )
        assertTrue(html.contains(code), "invite code missing")
        assertTrue(html.contains("<meta property=\"og:title\""), "og:title missing")
        assertTrue(html.contains("<meta property=\"og:description\""), "og:description missing")
        assertTrue(html.contains("<title>"), "title tag missing")

        // Route title and creator name are HTML-escaped, never raw.
        assertFalse(html.contains("<script>"), "raw script tag leaked")
        assertTrue(html.contains("&lt;script&gt;alert(&quot;x&quot;)&lt;/script&gt;"), "escaped title missing")
        assertTrue(html.contains("&amp; &quot;кавычки&quot; &#39;тест&#39;"), "escaped quotes missing")
        assertTrue(html.contains("alice &amp; &lt;b&gt;"), "creator name not escaped")

        // The authenticated JSON preview endpoint is unchanged.
        val jsonPreview = client.get("/api/v1/invites/$code") { bearer(aliceToken) }
        assertEquals(HttpStatusCode.OK, jsonPreview.status, jsonPreview.bodyAsText())
        assertEquals(nastyTitle, jsonOf(jsonPreview.bodyAsText()).text("routeTitle"))
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/v1/invites/$code").status)
    }

    @Test
    fun `unknown expired and exhausted invites render a friendly 404 html page`() = testApplication {
        installApp()

        val unknown = client.get("/i/NOSUCHCODE")
        assertEquals(HttpStatusCode.NotFound, unknown.status, unknown.bodyAsText())
        assertTrue(unknown.htmlContentType().startsWith("text/html"))
        val unknownHtml = unknown.bodyAsText()
        assertTrue(unknownHtml.contains("Приглашение не найдено"))
        assertTrue(unknownHtml.contains("<!DOCTYPE html>"))
        assertFalse(unknownHtml.contains("walktogether://invite/"))

        // Expired invite.
        val expiredCode = client.createInvite()
        inviteRepository.forceExpire(expiredCode, OffsetDateTime.now(ZoneOffset.UTC).minusHours(1))
        val expired = client.get("/i/$expiredCode")
        assertEquals(HttpStatusCode.NotFound, expired.status, expired.bodyAsText())
        assertTrue(expired.bodyAsText().contains("Приглашение не найдено"))

        // Exhausted invite (maxUses = 1, accepted once).
        val exhaustedCode = client.createInvite(inviteBody = """{"maxUses":1}""")
        val accepted = client.post("/api/v1/invites/$exhaustedCode/accept") { bearer(bobToken) }
        assertEquals(HttpStatusCode.Created, accepted.status, accepted.bodyAsText())
        val exhausted = client.get("/i/$exhaustedCode")
        assertEquals(HttpStatusCode.NotFound, exhausted.status, exhausted.bodyAsText())
        assertTrue(exhausted.bodyAsText().contains("Приглашение не найдено"))
    }

    @Test
    fun `html escaping covers all special characters`() {
        assertEquals(
            "&lt;a href=&quot;x&quot; &amp; &#39;y&#39;&gt;",
            escapeHtml("""<a href="x" & 'y'>"""),
        )
        assertEquals("plain", escapeHtml("plain"))
    }
}
