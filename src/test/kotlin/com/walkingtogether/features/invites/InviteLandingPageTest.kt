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
        assertFalse(html.contains("<script>alert"), "raw title script leaked")
        assertEquals(
            1,
            Regex("<script").findAll(html).count(),
            "only the RuStore fallback script may be present",
        )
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
    fun `valid invite page has RuStore fallback links and guarded JS`() = testApplication {
        installApp()
        val code = client.createInvite()
        val html = client.get("/i/$code").bodyAsText()

        // Non-JS links: primary custom scheme + visible RuStore install button.
        assertTrue(html.contains("id=\"open-app\""), "primary link id missing")
        assertTrue(html.contains("href=\"walktogether://invite/$code\""), "deep link href missing")
        assertTrue(html.contains("data-code=\"$code\""), "invite code data attribute missing")
        assertTrue(html.contains("data-store=\"$RUSTORE_APP_URL\""), "store data attribute missing")
        assertTrue(html.contains("href=\"$RUSTORE_APP_URL\""), "RuStore fallback href missing")
        assertTrue(html.contains("Установить из RuStore"), "RuStore install button missing")
        assertTrue(html.contains("Открыть в Walk Together"), "primary button label missing")

        // Android Chrome intent URL: custom scheme + package + RuStore browser fallback.
        val encodedStore = "https%3A%2F%2Fwww.rustore.ru%2Fcatalog%2Fapp%2Fcom.yakov.spbwalker"
        assertTrue(
            html.contains(
                "intent://invite/$code#Intent;scheme=walktogether;package=com.yakov.spbwalker;" +
                    "S.browser_fallback_url=$encodedStore;end",
            ),
            "Android intent fallback missing",
        )
        assertTrue(html.contains("data-intent=\"intent://invite/$code#Intent;"), "intent data attribute missing")
        assertTrue(html.contains("var intentLink = openLink.getAttribute('data-intent') || '';"))

        // JS only redirects when the page is still visible after the app-open attempt.
        assertTrue(html.contains("visibilitychange"), "visibilitychange guard missing")
        assertTrue(html.contains("pagehide"), "pagehide guard missing")
        assertTrue(html.contains("if (document.hidden || document.visibilityState === 'hidden') markOpened();"))
        assertTrue(html.contains("FALLBACK_DELAY_MS = 2000"), "fallback delay missing")
        assertTrue(html.contains("if (!appOpened && !document.hidden && document.visibilityState !== 'hidden')"))
        assertTrue(html.contains("window.location.href = storeUrl"), "RuStore navigation missing")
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
        // The 404 page stays a plain friendly page: no app launch / store redirect.
        assertFalse(unknownHtml.contains("intent://"))
        assertFalse(unknownHtml.contains("Установить из RuStore"))
        assertFalse(unknownHtml.contains("visibilitychange"))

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
