# AGENTS.md — Backend Walk Together

Полный контекст проекта: [`../AGENTS.md`](../AGENTS.md) (читай первым).

## Agent skills

### Issue tracker

Задачи и спеки живут в GitHub Issues репозитория GOkFv/WalkingTogetherBackend. См. `docs/agents/issue-tracker.md`.

### Triage labels

Стандартные метки: `needs-triage`, `needs-info`, `ready-for-agent`, `ready-for-human`, `wontfix`. См. `docs/agents/triage-labels.md`.

### Domain docs

Single-context: `GLOSSARY.md` в корне и `docs/adr/`. См. `docs/agents/domain.md`.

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
- Перед PR: `gradlew clean build` + `gradlew test` (259 тестов), без реальных секретов.

## Известные остатки

- Доменные API (routes/walks/participants/invites/chat/media) — есть; чат также отдаётся по WebSocket: `/routes/{id}/chat/ws` (один маршрут) и `/chat/ws` (все маршруты пользователя, аудитория считается на каждый broadcast), in-process `ChatHub`, брокера нет.
- Прогулки: `GET /walks` (только не удалённые), `PATCH /walks/{id}` (title: null/нет поля — не менять, blank — очистить, trim ≤120), `DELETE /walks/{id}` (soft delete, повторно → 404), `GET /walks/{id}/track-points` (owner only, сортировка seq/time); всё owner-only, soft-deleted walk → 404.
- Read-статусы чата: Flyway V4 `chat_reads(user_id, route_id, last_read_id, updated_at, PK(user_id, route_id))`; `GET /api/v1/chat/unread` (items только с `count > 0`, `total`; свои и удалённые сообщения не считаются) и `POST /api/v1/routes/{id}/read` (body `{lastMessageId}`, идемпотентный монотонный upsert, 200 `{routeId, lastReadId}`).
- Медиа: Flyway V5 `user_media` (id, user_id CASCADE, route_id/walk_id SET NULL, kind PHOTO/VIDEO, storage_path, mime_type, size_bytes, latitude/longitude, created_at, deleted_at; индексы user_id/route_id/walk_id). `POST /api/v1/media` (multipart `file` + `kind?`/`routeId?`/`walkId?`/`latitude?`/`longitude?`), `GET /api/v1/media?routeId=&walkId=`, `GET /api/v1/media/{id}/content`, `DELETE /api/v1/media/{id}`. Файлы — `{MEDIA_ROOT}/{userId}/{uuid}.{ext}` (env `MEDIA_ROOT`, default `./data/media`), бинарь не в БД; только владелец (участники маршрута доступа к медиа не получают); привязка к route/walk — только owner и активный ресурс; лимиты фото 25 МиБ / видео 200 МиБ (413 `payload_too_large`); MIME-whitelist (SVG и неизвестные → 400); DELETE — soft delete строки + удаление файла. Файлы при удалении пользователя каскадно из БД не удаляются (нужен фоновый GC).
- Push: Flyway V3 `push_tokens`, `/api/v1/push/tokens` (POST/DELETE/GET, JWT), `RuStorePushSender` → `POST https://vkpns.rustore.ru/v1/projects/{projectId}/messages:send` (Bearer service token, `channel_id=chat_messages`), асинхронный хук в `ChatRoutes` на `created=true`; аудитория владелец+участники минус отправитель; заголовок=`senderName` (≤100), тело=`<routeTitle>: <message>` (≤500); 404/`NOT_FOUND` удаляет токен, 401/403/429/5xx только лог. **FCM не используется — push получает только RuStore-приложение на устройстве**; доставка best-effort без ретраев. `notifications` — схема есть, эндпоинтов нет.
- Refresh/verify email/rate limit — не реализованы.
- CORS `anyHost()` — сузить перед публичным деплоем.
