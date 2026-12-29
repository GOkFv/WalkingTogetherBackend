package com.walkingtogether.features.invites

import com.walkingtogether.core.http.NotFoundException
import com.walkingtogether.features.invites.models.InvitePreviewResponse
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.call
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/**
 * Public short invite link: `GET /i/{code}` (registered OUTSIDE `auth-jwt`).
 *
 * The page only renders the invite's public preview fields (route title, creator
 * name, code) and a `walktogether://invite/{code}` button plus a RuStore install
 * link. If the app is not installed, the button falls back to the official
 * RuStore page (JS on Android Chrome uses an intent URL with RuStore as
 * `browser_fallback_url`; other browsers use a visibility-guarded timer). Without
 * JS the custom-scheme link and the "Установить из RuStore" link still work as
 * plain anchors. Invalid, expired, exhausted or unknown codes render a friendly
 * 404 HTML page. The authenticated JSON endpoint `GET /api/v1/invites/{code}` is
 * unchanged.
 */
fun Route.inviteLandingRoutes(inviteService: InviteService) {
    get("/i/{code}") {
        val preview = try {
            inviteService.preview(call.parameters["code"])
        } catch (_: NotFoundException) {
            null
        }
        if (preview == null) {
            call.respondText(
                renderInviteNotFoundHtml(),
                INVITE_HTML_CONTENT_TYPE,
                HttpStatusCode.NotFound,
            )
        } else {
            call.respondText(
                renderInviteLandingHtml(preview),
                INVITE_HTML_CONTENT_TYPE,
                HttpStatusCode.OK,
            )
        }
    }
}

private val INVITE_HTML_CONTENT_TYPE = ContentType.parse("text/html; charset=utf-8")

/** Official RuStore page for the app: opens RuStore or its web storefront. */
internal const val RUSTORE_APP_URL = "https://www.rustore.ru/catalog/app/com.yakov.spbwalker"

/** HTML-escapes text/attribute values; the landing page never echoes raw user input. */
internal fun escapeHtml(raw: String): String = buildString(raw.length + 16) {
    for (ch in raw) {
        when (ch) {
            '&' -> append("&amp;")
            '<' -> append("&lt;")
            '>' -> append("&gt;")
            '"' -> append("&quot;")
            '\'' -> append("&#39;")
            else -> append(ch)
        }
    }
}

/** Landing page for an active invite. Only title/creator/code are exposed. */
internal fun renderInviteLandingHtml(preview: InvitePreviewResponse): String {
    val title = escapeHtml(preview.routeTitle)
    val creator = escapeHtml(preview.creatorName)
    val code = escapeHtml(preview.code)
    val deepLink = escapeHtml("walktogether://invite/${preview.code}")
    val rustoreUrl = escapeHtml(RUSTORE_APP_URL)
    // Android Chrome intent URL: launch the app if installed, otherwise hand the
    // user straight to the official RuStore page via browser_fallback_url.
    val intentLink = escapeHtml(
        "intent://invite/${preview.code}#Intent;scheme=walktogether;" +
            "package=com.yakov.spbwalker;S.browser_fallback_url=" +
            URLEncoder.encode(RUSTORE_APP_URL, StandardCharsets.UTF_8) + ";end",
    )
    val ogTitle = escapeHtml("Приглашение в маршрут «${preview.routeTitle}»")
    val ogDescription = escapeHtml(
        "${preview.creatorName} приглашает в маршрут «${preview.routeTitle}». Код: ${preview.code}",
    )
    return buildString {
        append(
            """
            <!DOCTYPE html>
            <html lang="ru">
            <head>
            <meta charset="utf-8">
            <meta name="viewport" content="width=device-width, initial-scale=1">
            <title>Приглашение в маршрут «$title» — Walk Together</title>
            <meta name="description" content="$ogDescription">
            <meta name="theme-color" content="#F28C28">
            <meta property="og:type" content="website">
            <meta property="og:site_name" content="Walk Together">
            <meta property="og:title" content="$ogTitle">
            <meta property="og:description" content="$ogDescription">
            <meta name="twitter:card" content="summary">
            <meta name="twitter:title" content="$ogTitle">
            <meta name="twitter:description" content="$ogDescription">
            <style>
            * { box-sizing: border-box; }
            body {
              margin: 0; min-height: 100vh; padding: 24px 16px;
              font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, Arial, sans-serif;
              background: linear-gradient(160deg, #FF9A3D 0%, #F28C28 45%, #FFF6EC 45%, #FFFFFF 100%);
              color: #2B2B2B; display: flex; align-items: flex-start; justify-content: center;
            }
            .card {
              width: 100%; max-width: 420px; margin-top: 8vh; background: #FFFFFF;
              border-radius: 20px; padding: 28px 24px 24px; text-align: center;
              box-shadow: 0 12px 32px rgba(120, 60, 10, 0.22);
            }
            .badge {
              display: inline-block; padding: 6px 14px; border-radius: 999px;
              background: #FFF1E2; color: #C96512; font-size: 13px; font-weight: 700;
              letter-spacing: 0.3px; margin-bottom: 14px;
            }
            h1 { margin: 0 0 10px; font-size: 25px; line-height: 1.25; color: #1F1F1F; }
            .creator { margin: 0 0 6px; font-size: 16px; color: #555; }
            .creator b { color: #1F1F1F; }
            .lead { margin: 0 0 20px; font-size: 15px; line-height: 1.45; color: #666; }
            .open {
              display: block; width: 100%; padding: 15px 18px; border-radius: 14px;
              background: #F28C28; color: #FFFFFF; text-decoration: none;
              font-size: 17px; font-weight: 700; box-shadow: 0 6px 16px rgba(242, 140, 40, 0.35);
            }
            .open:active { background: #D97716; }
            .store {
              display: block; width: 100%; margin-top: 12px; padding: 13px 18px;
              border-radius: 14px; background: #FFFFFF; color: #C96512;
              text-decoration: none; font-size: 15px; font-weight: 700;
              border: 2px solid #F28C28;
            }
            .store:active { background: #FFF1E2; }
            .store-hint { margin: 12px 0 0; font-size: 12px; line-height: 1.5; color: #8A8A8A; }
            .code-box {
              margin: 20px 0 14px; padding: 12px; border-radius: 12px;
              background: #FFF8F1; border: 1px dashed #F2B37A;
            }
            .code-label { display: block; font-size: 12px; color: #9A6A3B; margin-bottom: 4px; }
            .code { font-size: 24px; font-weight: 800; letter-spacing: 3px; color: #1F1F1F; }
            .hint { margin: 0; font-size: 13px; line-height: 1.5; color: #6B6B6B; }
            .hint b { color: #444; }
            .footer { margin-top: 18px; font-size: 12px; color: #A0A0A0; }
            </style>
            </head>
            <body>
            <main class="card">
              <div class="badge">WALK TOGETHER</div>
              <h1>$title</h1>
              <p class="creator"><b>$creator</b> приглашает в маршрут</p>
              <p class="lead">Откройте приглашение в приложении и присоединяйтесь к прогулке.</p>
              <a class="open" id="open-app" href="$deepLink" data-code="$code" data-store="$rustoreUrl" data-intent="$intentLink">Открыть в Walk Together</a>
              <a class="store" href="$rustoreUrl" rel="noopener">Установить из RuStore</a>
              <p class="store-hint">Если приложение ещё не установлено, откроется RuStore.</p>
              <div class="code-box">
                <span class="code-label">Код приглашения</span>
                <span class="code">$code</span>
              </div>
              <p class="hint">Код можно ввести в приложении вручную: <b>«Люди → Найти спутников → Ввести код»</b>.</p>
              <div class="footer">Walk Together · прогулки вместе</div>
            </main>
            <script>
            (function () {
              var openLink = document.getElementById('open-app');
              if (!openLink) return;
              var storeUrl = openLink.getAttribute('data-store');
              if (!storeUrl) return;
              var code = openLink.getAttribute('data-code') || '';
              var deepLink = openLink.getAttribute('href') || ('walktogether://invite/' + encodeURIComponent(code));
              // Android Chrome understands intent:// and can hand the user to
              // RuStore itself via browser_fallback_url when the app is missing.
              // The full intent URL (with RuStore fallback) is built server-side.
              var intentLink = openLink.getAttribute('data-intent') || '';
              var isAndroid = /Android/i.test(navigator.userAgent || '');
              var FALLBACK_DELAY_MS = 2000;
              var appOpened = false;
              var fallbackTimer = null;
              function markOpened() {
                appOpened = true;
                if (fallbackTimer) {
                  window.clearTimeout(fallbackTimer);
                  fallbackTimer = null;
                }
              }
              // The page becomes hidden/leaves when the app actually opens: do not
              // send that user to the store in that case.
              document.addEventListener('visibilitychange', function () {
                if (document.hidden || document.visibilityState === 'hidden') markOpened();
              });
              window.addEventListener('pagehide', markOpened);
              openLink.addEventListener('click', function (event) {
                if (event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) return;
                event.preventDefault();
                appOpened = false;
                if (fallbackTimer) window.clearTimeout(fallbackTimer);
                var target = (isAndroid && intentLink) ? intentLink : deepLink;
                fallbackTimer = window.setTimeout(function () {
                  fallbackTimer = null;
                  // Still visible after the attempt => the app did not open:
                  // continue to the official RuStore page (or its web storefront).
                  if (!appOpened && !document.hidden && document.visibilityState !== 'hidden') {
                    window.location.href = storeUrl;
                  }
                }, FALLBACK_DELAY_MS);
                window.location.href = target;
              });
            })();
            </script>
            </body>
            </html>
            """.trimIndent(),
        )
    }
}

/** Friendly 404 page for an unknown, expired, exhausted or deleted invite. */
internal fun renderInviteNotFoundHtml(): String = buildString {
    append(
        """
        <!DOCTYPE html>
        <html lang="ru">
        <head>
        <meta charset="utf-8">
        <meta name="viewport" content="width=device-width, initial-scale=1">
        <title>Приглашение не найдено — Walk Together</title>
        <meta name="theme-color" content="#F28C28">
        <meta property="og:type" content="website">
        <meta property="og:title" content="Приглашение не найдено — Walk Together">
        <meta property="og:description" content="Приглашение недействительно, истекло или уже использовано.">
        <style>
        * { box-sizing: border-box; }
        body {
          margin: 0; min-height: 100vh; padding: 24px 16px;
          font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, Arial, sans-serif;
          background: linear-gradient(160deg, #FF9A3D 0%, #F28C28 45%, #FFF6EC 45%, #FFFFFF 100%);
          color: #2B2B2B; display: flex; align-items: flex-start; justify-content: center;
        }
        .card {
          width: 100%; max-width: 420px; margin-top: 10vh; background: #FFFFFF;
          border-radius: 20px; padding: 30px 24px 26px; text-align: center;
          box-shadow: 0 12px 32px rgba(120, 60, 10, 0.22);
        }
        .badge {
          display: inline-block; padding: 6px 14px; border-radius: 999px;
          background: #FFF1E2; color: #C96512; font-size: 13px; font-weight: 700; margin-bottom: 14px;
        }
        h1 { margin: 0 0 12px; font-size: 24px; line-height: 1.25; color: #1F1F1F; }
        p { margin: 0 0 12px; font-size: 15px; line-height: 1.5; color: #666; }
        .hint { font-size: 13px; color: #7A7A7A; margin-bottom: 0; }
        .hint b { color: #444; }
        </style>
        </head>
        <body>
        <main class="card">
          <div class="badge">WALK TOGETHER</div>
          <h1>Приглашение не найдено</h1>
          <p>Ссылка недействительна, истекла или уже использована. Попросите отправителя создать новое приглашение.</p>
          <p class="hint">Если у вас есть код, введите его в приложении: <b>«Люди → Найти спутников → Ввести код»</b>.</p>
        </main>
        </body>
        </html>
        """.trimIndent(),
    )
}
