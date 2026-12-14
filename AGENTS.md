# AGENTS.md — Backend Walk Together

Полный контекст проекта: [`../AGENTS.md`](../AGENTS.md) (читай первым).

## Зона

Только этот репозиторий (Ktor/PostgreSQL). Android — `..\Walking_Together`, не менять.

## Команды

```powershell
$env:JWT_SECRET = 'local-dev-secret-at-least-32-characters'
$env:DB_PASSWORD = 'walking123'
.\gradlew.bat test
.\gradlew.bat build
.\gradlew.bat run          # http://127.0.0.1:8080/health
```

## Жёсткие правила

- Схема — только Flyway (`src/main/resources/db/migration`). Не возвращай `SchemaUtils.create`.
- Секреты — только env (`JWT_SECRET`, `DB_PASSWORD`, `RUSTORE_PUSH_SERVICE_TOKEN`); `.env` не коммитить, обновляй `.env.example`. Пустые `RUSTORE_PUSH_PROJECT_ID`/`RUSTORE_PUSH_SERVICE_TOKEN` → push disabled (no-op), старт не блокируют.
- JWT `userId` — `Long`; `users.id` — `BIGINT`; пароли — BCrypt cost 12.
- Ошибки — JSON `{error, message}` через `StatusPages`; не свети стектрейсы.
- Перед PR: `gradlew clean build` + `gradlew test` (203 теста), без реальных секретов.

## Известные остатки

- Доменные API (routes/walks/participants/invites/chat) — есть; чат также отдаётся по WebSocket: `/routes/{id}/chat/ws` (один маршрут) и `/chat/ws` (все маршруты пользователя, аудитория считается на каждый broadcast), in-process `ChatHub`, брокера нет.
- Push: Flyway V3 `push_tokens`, `/api/v1/push/tokens` (POST/DELETE/GET, JWT), `RuStorePushSender` → `POST https://vkpns.rustore.ru/v1/projects/{projectId}/messages:send` (Bearer service token, `channel_id=chat_messages`), асинхронный хук в `ChatRoutes` на `created=true`; аудитория владелец+участники минус отправитель; заголовок=`senderName` (≤100), тело=`<routeTitle>: <message>` (≤500); 404/`NOT_FOUND` удаляет токен, 401/403/429/5xx только лог. **FCM не используется — push получает только RuStore-приложение на устройстве**; доставка best-effort без ретраев. `notifications` — схема есть, эндпоинтов нет.
- Refresh/verify email/rate limit — не реализованы.
- CORS `anyHost()` — сузить перед публичным деплоем.
