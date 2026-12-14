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
- Секреты — только env (`JWT_SECRET`, `DB_PASSWORD`); `.env` не коммитить, обновляй `.env.example`.
- JWT `userId` — `Long`; `users.id` — `BIGINT`; пароли — BCrypt cost 12.
- Ошибки — JSON `{error, message}` через `StatusPages`; не свети стектрейсы.
- Перед PR: `gradlew clean build` + `gradlew test` (181 тест), без реальных секретов.

## Известные остатки

- Доменные API (routes/walks/participants/invites/chat) — есть; чат также отдаётся по WebSocket: `/routes/{id}/chat/ws` (один маршрут) и `/chat/ws` (все маршруты пользователя, аудитория считается на каждый broadcast), in-process `ChatHub`, брокера нет; notifications — схема есть, эндпоинтов нет.
- Refresh/verify email/rate limit — не реализованы.
- CORS `anyHost()` — сузить перед публичным деплоем.
