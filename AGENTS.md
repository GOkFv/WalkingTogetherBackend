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
- Перед PR: `gradlew clean build` + `gradlew test` (сейчас 337 тестов; 3 Postgres-only теста skipped без `POSTGRES_TEST_DB_URL`), без реальных секретов.

## Известные остатки

- Доменные API (routes/walks/participants/invites/chat/media) — есть; чат также отдаётся по WebSocket: `/routes/{id}/chat/ws` (один маршрут) и `/chat/ws` (все маршруты пользователя, аудитория считается на каждый broadcast), in-process `ChatHub`, брокера нет.
- Прогулки: `GET /walks` (только не удалённые), `PATCH /walks/{id}` (title: null/нет поля — не менять, blank — очистить, trim ≤120), `DELETE /walks/{id}` (soft delete, повторно → 404), `GET /walks/{id}/track-points` (owner only, сортировка seq/time); всё owner-only, soft-deleted walk → 404.
- Map matching трека (`WalkMapMatchingPlanner`/`OsrmFootMapMatcher`): пауза >60 с не разрывает run, если точки до/после в пределах 50 м (остановка на месте); уход >50 м остаётся разрывом, как и скачок >200 км/ч или dt<=0. Порог синхронизирован с Android `TrackSpeedStyle.MAX_STATIONARY_BRIDGE_METERS=50`: иначе остановка на минуту рисовалась дырой в road-matched треке (walk 100: 5 runs → 1).
- Read-статусы чата: Flyway V4 `chat_reads(user_id, route_id, last_read_id, updated_at, PK(user_id, route_id))`; `GET /api/v1/chat/unread` (items только с `count > 0`, `total`; свои и удалённые сообщения не считаются) и `POST /api/v1/routes/{id}/read` (body `{lastMessageId}`, идемпотентный монотонный upsert, 200 `{routeId, lastReadId}`).
- Медиа: Flyway V5 `user_media` (id, user_id CASCADE, route_id/walk_id SET NULL, kind PHOTO/VIDEO, storage_path, mime_type, size_bytes, latitude/longitude, created_at, deleted_at; индексы user_id/route_id/walk_id) + V30 `direct_peer_id` (nullable, FK users SET NULL). `POST /api/v1/media` (multipart `file` + `kind?`/`routeId?`/`walkId?`/`peerId?`/`latitude?`/`longitude?`), `GET /api/v1/media?routeId=&walkId=`, `GET /api/v1/media/{id}/content`, `DELETE /api/v1/media/{id}`. Файлы — `{MEDIA_ROOT}/{userId}/{uuid}.{ext}` (env `MEDIA_ROOT`, default `./data/media`), бинарь не в БД. Привязка к route/walk — только участник/владелец активного ресурса; content: владелец ИЛИ участник маршрута (для route-медиа) ИЛИ `direct_peer_id` (для фото личного чата); list/delete — только владелец, при этом личные фото (`direct_peer_id IS NOT NULL`) исключены из `GET /api/v1/media`. `peerId` — только `kind=PHOTO`, только друг, без route/walk, `route_id`/`walk_id` = NULL. Лимиты фото 25 МиБ / видео 200 МиБ (413 `payload_too_large`); MIME-whitelist (SVG и неизвестные → 400); DELETE — soft delete строки + удаление файла. Файлы при удалении пользователя каскадно из БД не удаляются (нужен фоновый GC).
- Личные сообщения: Flyway V20 `direct_messages` + V30 `image_url`; `GET/POST /api/v1/direct-messages/{otherUserId}` (только друзья; `afterId`; ответ `items: [{id,senderId,recipientId,text,createdAt,imageUrl?}]`), `POST /api/v1/direct-messages/{otherUserId}/read`. Отправка `{text?, imageUrl?}`: хотя бы одно поле, `text` ≤2000 после trim; `imageUrl` — только локальный `/api/v1/media/{id}/content` фото, загруженного отправителем с `peerId=otherUserId` (иначе 400/403). Превью пустого текста с фото — `📷 Фото`.
- Push: Flyway V3 `push_tokens`, `/api/v1/push/tokens` (POST/DELETE/GET, JWT), `RuStorePushSender` → `POST https://vkpns.rustore.ru/v1/projects/{projectId}/messages:send` (Bearer service token, `channel_id=chat_messages`), асинхронный хук в `ChatRoutes` на `created=true`; аудитория владелец+участники минус отправитель; заголовок=`senderName` (≤100), тело=`<routeTitle>: <message>` (≤500); 404/`NOT_FOUND` удаляет токен, 401/403/429/5xx только лог. **FCM не используется — push получает только RuStore-приложение на устройстве**; доставка best-effort без ретраев. В `ChatPushNotifier` до любых проверок push/токенов пишутся строки inbox (V29, см. ниже), поэтому push-выключение/отсутствие токена не теряет уведомление.
- Inbox уведомлений: Flyway V29 `server_notifications` (user_id CASCADE, type CHECK `DIRECT_MESSAGE|ROUTE_UPDATED|ROUTE_CANCELLED|ROUTE_INVITE|USER_JOINED|USER_LEFT`, title, body, actor_id SET NULL, actor_name, route_id, route_title, invite_code, created_at, read_at; индексы `(user_id,id)` и `(user_id,read_at)`). `GET /api/v1/notifications?afterId=0&limit=100` (JWT; `afterId` нет/0 → последние `limit` по возрастанию id; `afterId>0` → `id>afterId` по возрастанию; limit 1..200) → `{items:[{id,type,title,body,actorId?,actorName?,routeId?,routeTitle?,inviteCode?,createdAt,read}]}`; `POST /api/v1/notifications/read` `{ids:[]}` → `{marked}` (только строки текущего пользователя, пустой список → 0). Пишутся: DIRECT_MESSAGE (DM-получателю, тело `<actor>: <текст|📷 Фото>`), события маршрута всем получателям кроме актёра (join → USER_JOINED, leave → USER_LEFT, update/points → ROUTE_UPDATED, cancel → ROUTE_CANCELLED, accept invite → USER_JOINED), ROUTE_INVITE targeted-друзьям при `invite-friends` (routeId/routeTitle/inviteCode/actor). Сервис — `features/notifications/ServerNotificationService`; в `configureHttp` инбокс опционален (`serverNotificationService = null` в тестах), в `Application.module()` включён.
- Лимиты участников: `InputValidation.maxParticipants` 1..10000; маршруты `MAX_PARTICIPANTS = DEFAULT_MAX_PARTICIPANTS = 10000` (V31 меняет только DB DEFAULT, сохранённые строки не трогает); события получили `maxParticipants` (V31: NOT NULL DEFAULT 10000 CHECK 1..10000; request/DTO/ValidatedEvent/EventRecord), создатель считается участником, join атомарный (блокировка строки события), при заполнении `409 event_full`, повторный join существующего участника идемпотентен (200).
- Каталог сообщества `GET /api/v1/community/routes` («Маршруты»/«Обзор»): сортировка по умолчанию (sort отсутствует/пустой/неизвестный) = `new` — `createdAt DESC`, детерминированный tie-break `routeId DESC`; `popular`/`distance` используют тот же tie-break после своей метрики. `CommunityRouteService.catalog` сортирует через `communityCatalogComparator(sortMode)` (pure, покрыт `CommunityCatalogSortTest`).
- Публичная короткая ссылка-приглашение: `GET /i/{code}` зарегистрирован ВНЕ `authenticate("auth-jwt")` (рядом с `/place-images`), резолвит через `InviteService.preview`; валидный инвайт → `200 text/html; charset=utf-8` (экранированные title/creator, код, кнопка `walktogether://invite/<CODE>`, кнопка «Установить из RuStore» на `https://www.rustore.ru/catalog/app/com.yakov.spbwalker`, подсказка «Люди → Найти спутников → Ввести код», OpenGraph/title, orange/white), иначе → HTML `404`. JS-фолбэк только по клику на «Открыть в Walk Together»: без JS href остаётся `walktogether://invite/<CODE>`; на Android Chrome используется `intent://invite/<CODE>#Intent;scheme=walktogether;package=com.yakov.spbwalker;S.browser_fallback_url=<RuStore>;end`, иначе custom scheme; `visibilitychange`/`pagehide` помечают успешный запуск приложения, и только если через 2 с страница всё ещё видима (`!appOpened && !document.hidden`), выполняется переход на RuStore. 404-страница без скрипта/редиректов. `StatusPages` для 404 под `/i/` НЕ подменяет ответ JSON-ошибкой (no-op в status-хендлере). JSON `GET /api/v1/invites/{code}` не изменён.
- Друзья в inbox: V32 расширяет CHECK `server_notifications_type_check` типами `FRIEND_REQUEST`, `FRIEND_ACCEPTED`. `ChatPushNotifier.dispatchFriendRequest/Accepted` (и публичные `notifyFriendRequest/Accepted`) пишут строку до проверок push/токенов; `FriendService` передаёт `actorId`. Заголовки/тела ровно как у push (`Заявка в друзья` / `<Имя> хочет добавить вас в друзья`; `Заявка принята` / `<Имя> принял(а) вашу заявку в друзья`), `actorId/actorName` заполнены, route-поля null; push и inbox используют общие хелперы `ServerNotificationService.friendRequestBody/friendAcceptedBody`, поэтому тексты совпадают (Android дедупит push по title+body).
- Игра «Погоня за монстрами» удалена из продукта: `features/game`, `resources/game`, игровые тесты, wiring и зависимость `exposed-json` удалены. `V33__game.sql` остаётся в истории Flyway (production уже применил V33); `V34__remove_game.sql` удаляет `game_bots`, `game_sessions`, `user_game_stats` и все игровые данные. Эндпоинтов `/api/v1/game` больше нет; короткие ссылки `/i/{code}` и V32-уведомления друзей сохранены.
- Refresh/verify email/rate limit — не реализованы.
- CORS `anyHost()` — сузить перед публичным деплоем.
