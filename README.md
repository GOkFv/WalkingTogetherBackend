# 🚶 Walking Together Backend

> **AI/DSH:** контекст и правила — [`AGENTS.md`](AGENTS.md), общий контекст — [`../AGENTS.md`](../AGENTS.md).
> Актуальное состояние: Flyway V1/V2/V3/V4/V5/V6/V7, env-конфиг, `/health`, `/api/v1/routes` (+ участники, инвайты, чат polling + WebSocket по маршруту и по всем маршрутам пользователя, read-статусы чата), `/api/v1/walks` (+ правка title, soft delete, чтение трека), медиа пользователя `/api/v1/media` (фото/видео на диске, Flyway V5), RuStore Push для сообщений чата (FCM не используется), лента «Места» `/api/v1/places/feed` (+ публичные обложки `/place-images/{name}.jpg`), серверный профиль `/api/v1/profile` (+ `/profile/avatar`; Flyway V6/V7), 283 теста.

Backend-сервер для мобильного приложения **Walking Together** — платформы для совместных прогулок, создания маршрутов и поиска спутников.

Kotlin 2.3 · Ktor 3.4 · Exposed 0.49 · PostgreSQL 16 · HikariCP · Flyway · JWT · BCrypt

---

## 🧱 Технологии

* **Ktor** — HTTP-сервер и плагины (ContentNegotiation, StatusPages, CallLogging, CORS, Compression, WebSockets)
* **Exposed** — доступ к БД
* **Flyway** — версионированные миграции схемы
* **HikariCP** — пул соединений (10 соединений, таймауты)
* **PostgreSQL 16**
* **JWT (Auth0)** — access-токены HMAC256
* **BCrypt** — хеширование паролей (cost 12)
* **Logback** — логирование

---

## 🔐 Конфигурация (переменные окружения)

Все секреты и настройки читаются из окружения. Значения по умолчанию есть **только** для не-секретных локальных параметров.

| Переменная | Обязательна | По умолчанию | Назначение |
|---|---|---|---|
| `JWT_SECRET` | **да** (≥ 32 символов) | — | HMAC256-ключ подписи токенов |
| `DB_PASSWORD` | **да** | — | Пароль PostgreSQL |
| `DB_URL` | нет | `jdbc:postgresql://127.0.0.1:5432/walking_db` | JDBC URL |
| `DB_USER` | нет | `walking` | Пользователь PostgreSQL |
| `JWT_ISSUER` | нет | `walkingtogether` | `iss` токена |
| `JWT_AUDIENCE` | нет | `walkingtogether` | `aud` токена |
| `JWT_TTL_MINUTES` | нет | `60` | Время жизни access-токена |
| `PORT` | нет | `8080` | HTTP-порт (`application.conf`: `port = ${?PORT}`) |
| `RUSTORE_PUSH_PROJECT_ID` | нет | — (пусто) | Project id RuStore Push; пусто → push выключен |
| `RUSTORE_PUSH_SERVICE_TOKEN` | нет | — (пусто) | Service token RuStore Push (секрет, не логируется); пусто → push выключен |
| `MEDIA_ROOT` | нет | `./data/media` | Каталог файлов медиа (фото/видео) на диске; создаётся при первой загрузке |
| `OSRM_URL` | нет | — (пусто) | URL внутреннего OSRM с профилем `foot` (например `http://osrm:5000`); пусто → map matching выключен |

Если `JWT_SECRET` или `DB_PASSWORD` не заданы (или `JWT_SECRET` короче 32 символов), приложение **падает на старте** с понятным сообщением — без «тихих» дефолтных секретов.

RuStore Push **необязателен**: если хотя бы одна из переменных `RUSTORE_PUSH_*` пуста, backend стартует и чат работает как обычно, а отправка push становится no-op (HTTP-клиент даже не создаётся). Обе переменные заданы → push включён; сервис-токен никогда не пишется в лог.

Скопируйте `.env.example` → `.env` (для Docker Compose) или задайте переменные в окружении IDE/терминала.

```powershell
# PowerShell, локальный запуск
$env:JWT_SECRET   = ([guid]::NewGuid().ToString('N') + [guid]::NewGuid().ToString('N'))
$env:DB_PASSWORD  = 'change-me'
$env:DB_URL       = 'jdbc:postgresql://127.0.0.1:5432/walking_db'
$env:DB_USER      = 'walking'
$env:PORT         = '8080'
```

```bash
# bash / zsh, локальный запуск
export JWT_SECRET="$(openssl rand -hex 32)"
export DB_PASSWORD="change-me"
```

> `local.properties` (путь к Android SDK) больше не отслеживается git и добавлен в `.gitignore`.

---

## 🗄️ База данных и миграции

Схему создаёт **только Flyway** при старте приложения (`DatabaseFactory.init()`):

```
Flyway.configure()
    .dataSource(hikariDataSource)
    .baselineOnMigrate(true)
    .baselineVersion("1")
    .load()
    .migrate()
```

Миграции лежат в `src/main/resources/db/migration`:

| Файл | Содержимое |
|---|---|
| `V1__init_users.sql` | `users` (BIGSERIAL PK, `password_hash`, `email_verified`, `created_at`, `updated_at`) |
| `V2__domain.sql` | доводит существующую `users` (rename `password`→`password_hash`, `id`→BIGINT, недостающие колонки) и создаёт `routes`, `route_points`, `walks`, `walk_participants`, `walk_track_points`, `chat_messages`, `notifications`, `invites` + индексы/триггеры |
| `V3__push_tokens.sql` | `push_tokens`: `user_id → users(id) ON DELETE CASCADE`, `token TEXT UNIQUE`, `platform` (по умолчанию `RUSTORE`), `created_at`/`updated_at`, индекс по `user_id` |
| `V4__chat_reads.sql` | `chat_reads`: `user_id`/`route_id` → `users`/`routes` (`ON DELETE CASCADE`), `last_read_id BIGINT NOT NULL DEFAULT 0`, `updated_at`, `PRIMARY KEY (user_id, route_id)`, индекс по `route_id` |
| `V5__user_media.sql` | `user_media`: медиа пользователя (`user_id` → `users` `ON DELETE CASCADE`, `route_id`/`walk_id` → `routes`/`walks` `ON DELETE SET NULL`, `kind` `PHOTO`/`VIDEO` + CHECK, `storage_path TEXT`, `mime_type`, `size_bytes`, `latitude`/`longitude`, `created_at`, `deleted_at`), индексы по `user_id`, `route_id`, `walk_id` |

Особенности:

* На **существующей** базе (таблица `users` уже создана старым `SchemaUtils.create`) Flyway делает **baseline версии 1** и применяет только `V2`. V1 при этом пропускается.
* На **чистой** базе применяются V1 и V2.
* `SchemaUtils.create()` из кода удалён — DDL в рантайме больше нет.
* Триггеры: `users/routes/walks.updated_at`; пересчёт `routes.current_participants` при insert/delete в `walk_participants`.
* Для локальной пересборки схемы (данных нет) удалите таблицы и функции и перезапустите приложение — Flyway создаст всё заново:

```sql
DROP TABLE IF EXISTS
  user_media, push_tokens, chat_reads, walk_track_points, walk_participants, chat_messages, notifications,
  invites, route_points, walks, routes, users, flyway_schema_history
CASCADE;
DROP FUNCTION IF EXISTS set_updated_at() CASCADE;
DROP FUNCTION IF EXISTS sync_route_participants() CASCADE;
```

> Если оставить пользовательские функции в `public`, Flyway посчитает схему непустой и сделает baseline вместо применения V1 (V2 при этом сама создаст `users`, но история будет «baseline + V2»).

---

## 🚀 Запуск

### Вариант 1 — локальный PostgreSQL

1. Создайте БД и пользователя:

```sql
CREATE DATABASE walking_db;
CREATE USER walking WITH PASSWORD 'change-me';
GRANT ALL PRIVILEGES ON DATABASE walking_db TO walking;
GRANT ALL ON SCHEMA public TO walking;
```

2. Задайте `JWT_SECRET` и `DB_PASSWORD` (см. выше) и запустите:

```bash
./gradlew run
```

Сервер: `http://127.0.0.1:8080`.

### Вариант 2 — Docker Compose (PostgreSQL + приложение)

```bash
cp .env.example .env      # задайте POSTGRES_PASSWORD и JWT_SECRET
docker compose up -d --build
```

`postgres` поднимается с healthcheck (`pg_isready`), `app` стартует только после `service_healthy`. Порт БД опубликован только на `127.0.0.1`.

Сборка образа: multi-stage `Dockerfile` (`eclipse-temurin:21-jdk` → `eclipse-temurin:21-jre`), запуск от непривилегированного пользователя.

---

## 📂 Структура проекта

```
com.walkingtogether
├── Application.kt              # main, DI, module(), configureHttp()
├── core
│   ├── config/AppConfig.kt     # env → конфигурация, fail-fast
│   ├── database/DatabaseFactory.kt   # Hikari + Flyway + ping/close
│   ├── http/                   # ApiException, ErrorResponse, HealthResponse
│   └── security                # JwtService, PasswordHasher
├── features/auth
│   ├── AuthRoutes.kt           # /auth/register, /auth/login, /me, /auth/me
│   ├── AuthService.kt          # suspend, withContext(Dispatchers.IO)
│   ├── AuthValidation.kt       # email/password/username
│   ├── AuthRepository.kt       # интерфейс + ExposedAuthRepository
│   ├── models/                 # DTO + внутренний User
│   └── table/Users.kt          # LongIdTable
├── features/routes             # /api/v1/routes + points (Exposed + сервис + DTO)
├── features/participants       # /api/v1/routes/{id}/join + /participants (участники)
├── features/chat               # /api/v1/routes/{id}/messages, read-статусы (/chat/unread, /routes/{id}/read) + WS /routes/{id}/chat/ws и /chat/ws
├── features/push               # /api/v1/push/tokens, RuStorePushSender, ChatPushNotifier
├── features/invites            # /api/v1/routes/{id}/invites + /invites/{code}[/accept]
├── features/walks              # /api/v1/walks: история, PATCH/DELETE, track-points:batch и GET track-points
├── features/media              # /api/v1/media: загрузка/list/скачивание/soft delete фото и видео (файлы на диске)
├── plugins                     # Security, Serialization, StatusPages, HttpPlugins, Routing
└── resources
    ├── application.conf
    └── db/migration/V1__init_users.sql, V2__domain.sql, V3__push_tokens.sql, V4__chat_reads.sql, V5__user_media.sql
```

---

## 🔑 API

Базовый URL: `http://<host>:8080`. Формат ошибок — всегда JSON `{"error": "<код>", "message": "<текст>"}`.

### `GET /health`

Проверяет БД (`SELECT 1`).

```json
{"status":"ok","database":"up","timestamp":"2026-01-01T00:00:00Z"}
```

`200 OK` — БД доступна, `503 Service Unavailable` + `{"status":"degraded","database":"down",...}` — нет.

### `POST /auth/register`

```json
{
  "email": "test@test.com",
  "password": "123456",
  "username": "walker"
}
```

`username` **необязателен**: если не передан (или пустой), сервер генерирует его из локальной части email.

* `201 Created` → `{"token":"JWT"}`
* `400` — невалидный email / пароль короче 6 / username вне 3..50 / битый JSON
* `409` — email уже зарегистрирован (`error = "email_already_exists"`)

### `POST /auth/login`

```json
{ "email": "test@test.com", "password": "123456" }
```

* `200 OK` → `{"token":"JWT"}`
* `400` — невалидный email / пустой пароль
* `401` — неверные креды (`error = "invalid_credentials"`)

### `GET /me` (и `GET /auth/me`)

Header: `Authorization: Bearer JWT_TOKEN`

```json
{ "id": 1, "email": "test@test.com", "username": "walker", "emailVerified": false }
```

* `401` — нет/битый/истёкший токен
* `404` — пользователь из токена не найден

### Domain API `/api/v1` (MVP)

Все эндпоинты требуют `Authorization: Bearer JWT_TOKEN`.

| Метод | Путь | Назначение |
|---|---|---|
| POST | `/api/v1/routes` | создать маршрут + точки |
| GET | `/api/v1/routes` | лента (`limit`, `offset`, `city`, `type`, `difficulty`) |
| GET | `/api/v1/routes/{id}` | детали + точки |
| PUT | `/api/v1/routes/{id}` | обновить (владелец) |
| PUT | `/api/v1/routes/{id}/points` | заменить точки (владелец) |
| DELETE | `/api/v1/routes/{id}` | soft delete (владелец) |
| POST | `/api/v1/routes/{id}/join` | вступить (идемпотентно: `201` новый, `200` повторный) |
| DELETE | `/api/v1/routes/{id}/join` | выйти (идемпотентно `200`, если не участник) |
| GET | `/api/v1/routes/{id}/participants` | участники: `{items, total, currentParticipants, maxParticipants}` |
| GET | `/api/v1/routes/{id}/messages` | сообщения маршрута (`afterId`, `limit`; polling) |
| POST | `/api/v1/routes/{id}/messages` | отправить сообщение (идемпотентно по `clientId`) |
| DELETE | `/api/v1/routes/{id}/messages/{messageId}` | soft delete (sender или владелец маршрута) |
| GET | `/api/v1/routes/{id}/chat/ws` | WebSocket-лента чата (JWT в header или `?token=`) |
| GET | `/api/v1/chat/ws` | WebSocket-лента чата по всем маршрутам пользователя (JWT в header или `?token=`) |
| GET | `/api/v1/chat/unread` | непрочитанные сообщения по всем маршрутам пользователя |
| POST | `/api/v1/routes/{id}/read` | отметить чат маршрута прочитанным до `lastMessageId` |
| POST | `/api/v1/push/tokens` | зарегистрировать/переназначить push-токен (`{token, platform?}`) |
| DELETE | `/api/v1/push/tokens` | удалить свой push-токен (`{token}`) |
| GET | `/api/v1/push/tokens` | свои push-токены (`{count, items}`) |
| POST | `/api/v1/routes/{id}/invites` | создать инвайт (только владелец; идемпотентно) |
| GET | `/api/v1/invites/{code}` | превью инвайта |
| POST | `/api/v1/invites/{code}/accept` | принять инвайт (идемпотентно) |
| GET | `/api/v1/notifications` | inbox текущего пользователя (`afterId`, `limit` 1..200, default 100; по возрастанию `id`) |
| POST | `/api/v1/notifications/read` | отметить свои уведомления прочитанными (`{"ids":[...]}` → `{"marked":N}`) |
| GET | `/api/v1/direct-messages/{otherUserId}` | личные сообщения с другом (`afterId`; `items`) |
| POST | `/api/v1/direct-messages/{otherUserId}` | отправить текст и/или фото (`{text?, imageUrl?}`) |
| POST | `/api/v1/direct-messages/{otherUserId}/read` | отметить личные сообщения прочитанными |
| GET | `/api/v1/events` | события (`limit`) |
| POST | `/api/v1/events` | создать событие (`maxParticipants` 1..10000, default 10000) |
| GET | `/api/v1/events/{id}` | событие (создатель считается участником) |
| POST | `/api/v1/events/{id}/join` | вступить (полно → `409 event_full`; повторный join участника идемпотентен) |
| POST | `/api/v1/events/{id}/leave` | выйти (создатель не может покинуть событие) |
| DELETE | `/api/v1/events/{id}` | отменить событие (только создатель) |
| POST | `/api/v1/walks` | начать прогулку |
| GET | `/api/v1/walks` | история своих прогулок |
| PATCH | `/api/v1/walks/{id}` | изменить `title` прогулки (владелец) |
| DELETE | `/api/v1/walks/{id}` | soft delete прогулки (владелец) |
| PATCH | `/api/v1/walks/{id}/finish` | завершить прогулку |
| POST | `/api/v1/walks/{id}/track-points:batch` | батч GPS-точек (≤500, дедуп) |
| GET | `/api/v1/walks/{id}/track-points` | точки трека прогулки для истории (владелец) |
| GET | `/api/v1/walks/{id}/quality` | диагностика GPS-трека: путь, скорость, разрывы, точность (владелец) |
| GET | `/api/v1/walks/{id}/matched-track` | дорожная геометрия трека через OSRM foot (владелец; 503 если OSRM недоступен) |
| POST | `/api/v1/media` | загрузить фото/видео (multipart; `routeId`/`walkId`/`peerId`; `peerId` — только PHOTO для друга, без route/walk) |
| GET | `/api/v1/media` | свои медиа (`routeId`, `walkId` — фильтры; фото личного чата не входят) |
| GET | `/api/v1/media/{id}/content` | владелец, участник маршрута (route-медиа) или `direct_peer_id` (фото личного чата) |
| DELETE | `/api/v1/media/{id}` | soft delete медиа + удалить файл (только владелец) |
| GET | `/i/{code}` | публичная HTML-страница приглашения (вне JWT; короткая ссылка `<base>/i/<CODE>`) |
| GET | `/api/v1/game/sessions/active` | активная игровая сессия: `{"session": GameStateDto|null}` |
| POST | `/api/v1/game/sessions` | начать/продолжить игру (`{mode, latitude, longitude}`; 201 новая / 200 активная) |
| GET | `/api/v1/game/sessions/{id}` | состояние сессии (advance ботов, без новых очков; `events: []`) |
| POST | `/api/v1/game/sessions/{id}/location` | координаты пользователя: дистанция, поимки, новый батч, авто-финиш |
| POST | `/api/v1/game/sessions/{id}/finish` | завершить (опционально `{latitude?, longitude?}`); идемпотентно → `GameResultDto` |
| GET | `/api/v1/game/profile` | игровой профиль и место в рейтинге |
| GET | `/api/v1/game/leaderboard` | рейтинг (`limit` 1..100, default 50; только сыгравшие) |

Чужой ресурс → `403`, отсутствующий → `404`, невалидные поля → `400` JSON.

Прогулки (все операции только для владельца; soft-deleted прогулка → `404`):

```json
// PATCH /api/v1/walks/1  {"title":"  Вечерняя  "} -> 200 WalkDto
// title отсутствует/null -> не менять; "   " -> очистить (title = null); trim; >120 -> 400
// DELETE /api/v1/walks/1 -> 204 (deleted_at, version + 1); повторно/неизвестно -> 404
// GET /api/v1/walks/1/track-points -> 200
{"items":[{"seq":0,"latitude":55.75,"longitude":37.61,"recordedAt":"2026-05-01T09:00:00Z","accuracy":5.0}]}
```

* `GET /api/v1/walks` возвращает только не удалённые прогулки (`deleted_at IS NULL`); `total` тоже их считает. После DELETE прогулка недоступна для PATCH/DELETE/finish/track-points (`404`), её точки трека больше не отдаются.
* PATCH с отсутствующим/null `title` или с неизменившимся значением — no-op (200, версия не растёт); фактическое изменение повышает `version` и обновляет `updatedAt`.
* `track-points`: сортировка `seq ASC`, затем `recordedAt ASC`, затем `id ASC`; пагинации/лимита нет (точек у прогулки ограниченное количество — батчи по 500); `recordedAt` — ISO-8601, присутствует всегда; `accuracy` отсутствует в JSON, если `NULL`; у прогулки без точек `items` — пустой массив. Чужой запрос → `403`, нет/удалена прогулка → `404`.
* `GET /api/v1/walks/{id}/quality` (только владелец; soft-deleted → `404`) возвращает
  `walkId`, `pointCount`, `durationSeconds`, `distanceMeters`, `straightLineMeters`,
  `zigzagRatio`, `maxGapSeconds`, `gapsOver60s`, `jumpCount`, `maxSpeedKmh`,
  `avgSpeedKmh`, `accuracy{count,avgMeters,p95Meters,maxMeters}`,
  `pointsOver20m`, `pointsOver30m`, `pointsWithoutAccuracy`. Расстояния — haversine
  в метрах; `avgSpeedKmh` — весь путь / вся длительность; `maxSpeedKmh` — максимум
  по сегментам; скачок — сегмент быстрее 200 км/ч, разрыв — пауза >60 с;
  `zigzagRatio = distanceMeters / straightLineMeters` (отсутствует при прямой <1 м);
  `p95Meters` — nearest-rank p95 по точкам с непустой accuracy; при отсутствии
  accuracy блок `accuracy` отсутствует, `pointsWithoutAccuracy = pointCount`.
  Старые прогулки без accuracy не ломают отчёт.
* `GET /api/v1/walks/{id}/matched-track` (owner-only, soft-deleted → `404`) просит
  OSRM (`OSRM_URL`, профиль `foot`) подтянуть трек к дорогам. Трек режется на
  непрерывные участки по тем же разрывам (пауза >60 с, скачок >200 км/ч),
  каждый участок равномерно прореживается до ≤60 точек (запас по скорости на
  1 vCPU), затем `radiuses` задаются из accuracy (10…20 м; без accuracy — 15 м).
  Ответ: `{walkId, sourcePointCount, runs:[{confidence, samples:[{latitude,longitude,timeMillis}]}]}`;
  `samples` — вершины дорожной геометрии OSRM, `timeMillis` интерполированы
  по расстоянию между сматченными точками. Исходные точки в БД не меняются.
  `OSRM_URL` пуст или OSRM упал/не вернул `Ok` → `503 map_matching_unavailable`;
  `NoMatch`/`NoSegment` → `200` с пустым `runs`. Android при ошибке оставляет
  сглаженный исходный трек. Сервис OSRM внутренний, порт наружу не публикуется;
  данные OSM © OpenStreetMap contributors (ODbL).

Участники маршрута (join публичный для любого авторизованного, владелец не нужен):

```json
// POST /api/v1/routes/1/join  ->  201 (первый раз) / 200 (повторно)
{"routeId":1,"userId":2,"userName":"bob","joinedAt":"2026-05-01T09:00:00Z","currentParticipants":2,"maxParticipants":5}

// DELETE /api/v1/routes/1/join  ->  200 (в т.ч. если не участник)
{"routeId":1,"userId":2,"currentParticipants":1,"maxParticipants":5}

// GET /api/v1/routes/1/participants
{"items":[{"userId":1,"userName":"alice","joinedAt":"2026-05-01T09:00:00Z"}],"total":1,"currentParticipants":1,"maxParticipants":5}
```

`currentParticipants` читается из `routes` после операции (его пересчитывают триггеры), поэтому ответы всегда отражают состояние БД. Повторный join не создаёт дубль; лимит мест → `409 route_full`.

Лимит участников маршрута и события — 1..10000; по умолчанию 10000 (V31 меняет только DB DEFAULT для `routes`, уже сохранённые значения не трогает; у событий колонка `max_participants` появилась в V31). Создатель события сразу считается участником; при заполнении новый участник получает `409 event_full`, повторный join существующего — `200`.

Серверный inbox уведомлений (JWT; fallback, когда RuStore push недоступен/выключен):

```json
// GET /api/v1/notifications?afterId=0&limit=100 -> 200
{"items":[{"id":123,"type":"DIRECT_MESSAGE","title":"Новое сообщение","body":"Anna: Привет",
  "actorId":53,"actorName":"Anna","routeId":78,"routeTitle":"Весенняя прогулка","inviteCode":"ABC123",
  "createdAt":"2026-12-29T16:00:00Z","read":false}]}

// POST /api/v1/notifications/read  {"ids":[123]} -> 200
{"marked":1}
```

* `afterId` отсутствует/0 → последние `limit` уведомлений (в ответе по возрастанию `id`); `afterId > 0` → только `id > afterId` по возрастанию. `limit` 1..200, default 100.
* `POST /notifications/read` меняет только строки текущего пользователя; неизвестные/чужие id игнорируются, `ids: []` → `marked: 0`. Отдельного decline-эндпоинта нет: отказ от инвайта = отметить уведомление прочитанным.
* Типы: `DIRECT_MESSAGE` (тело `<actor>: <текст|📷 Фото>`), `ROUTE_UPDATED` (детали/точки), `ROUTE_CANCELLED`, `ROUTE_INVITE` (routeId/routeTitle/inviteCode/actor), `USER_JOINED`, `USER_LEFT`, `FRIEND_REQUEST`, `FRIEND_ACCEPTED` (V32; заголовки/тексты совпадают с push: `Заявка в друзья` / `<Имя> хочет добавить вас в друзья`, `Заявка принята` / `<Имя> принял(а) вашу заявку в друзья`; actorId/actorName заполнены, route-поля null).
* Строки пишутся в `ChatPushNotifier` до проверок push/токенов: push остаётся best-effort, но уведомление сохраняется даже при выключенном push или отсутствии токена. События маршрута уходят всем получателям кроме актёра; `ROUTE_INVITE` — только выбранным друзьям при `POST /routes/{id}/invite-friends`.

Личные сообщения и фото (только между друзьями):

```json
// POST /api/v1/media  multipart: file, peerId=2 (kind=PHOTO) -> 201 MediaDto
// POST /api/v1/direct-messages/2  {"text":"","imageUrl":"/api/v1/media/1/content"} -> 201
{"id":1,"senderId":1,"recipientId":2,"text":"","createdAt":"2026-12-29T16:00:00Z","imageUrl":"/api/v1/media/1/content"}
```

* Фото личного чата загружается в `user_media` с `direct_peer_id=peerId` (`route_id`/`walk_id` = NULL), только `kind=PHOTO` и только друг; `GET /media` его не показывает. `GET /media/{id}/content` разрешён владельцу и `direct_peer_id`; `DELETE` — только владельцу.
* Отправка: `text` (trim, ≤2000) и/или `imageUrl`; `imageUrl` обязан быть локальным `/api/v1/media/{id}/content` фото, загруженного отправителем для этого получателя (`direct_peer_id = otherUserId`), иначе `400`/`403`. Пустой текст + фото → превью и inbox-тело `📷 Фото`.

Публичная короткая ссылка-приглашение (без JWT):

```text
GET /i/Y8BBAKV5 -> 200 text/html; charset=utf-8
```

* Активный инвайт → мобильная orange/white страница: экранированные название маршрута и имя создателя, код, кнопка «Открыть в Walk Together» на `walktogether://invite/<CODE>`, подсказка «Люди → Найти спутников → Ввести код», OpenGraph/title-теги. Никаких приватных данных, кроме title/creator/code.
* Неизвестный/истёкший/исчерпанный/удалённый инвайт → дружелюбная HTML-страница со статусом `404`. JSON-эндпоинт `GET /api/v1/invites/{code}` остался прежним (JWT).

Игра «Погоня за монстрами» (`/api/v1/game`, JWT; миграция V33: `game_sessions`, `game_bots` с `leg_geometry JSONB`, `user_game_stats`):

```json
// POST /api/v1/game/sessions  {"mode":"WALK","latitude":59.9343,"longitude":30.3351}
{"sessionId":1,"mode":"WALK","status":"ACTIVE","startedAt":"2026-12-29T12:00:00Z","batch":1,
 "distanceMeters":0.0,"botsCaught":0,"score":0,"catchRadiusMeters":30.0,"outsideCity":false,
 "bots":[{"id":1,"name":"Канашнабл","color":"#E4574C","latitude":59.935,"longitude":30.336,"speedKmh":4.4}],
 "events":[]}

// POST /api/v1/game/sessions/1/location  {"latitude":59.935,"longitude":30.336}
// events: [{"type":"BOT_CAUGHT","botId":1,"botName":"Канашнабл","points":100,"batch":1},
//          {"type":"NEW_BATCH","points":0,"batch":2}]

// POST /api/v1/game/sessions/1/finish -> GameResultDto
{"sessionId":1,"mode":"WALK","status":"FINISHED","startedAt":"...","finishedAt":"...",
 "distanceMeters":812.4,"botsCaught":2,"distancePoints":812,"botPoints":200,"score":1012,
 "totalScore":1012,"gamesPlayed":1,"botsCaughtTotal":2,"rank":1,"totalPlayers":1,
 "finishReason":"USER_FINISHED"}
```

* Только Санкт-Петербург: граница из `src/main/resources/game/spb_city_boundary.json` (GeoJSON MultiPolygon). Старт вне города → `400 outside_game_zone`; внутри сессии вне города очки/поимки не начисляются (`outsideCity=true`), 60 с подряд вне города → авто-финиш `OUTSIDE_CITY` (повторный вход сбрасывает таймер).
* 5 ботов в батче с фиксированными именами/цветами (`Канашнабл #E4574C`, `Чиболото #3FA66B`, `Кракозабрь #3C7DD9`, `Грандль #F2A33A`, `Юань-3 #8B5CF6`); WALK 4–5 км/ч, BIKE 12–15 км/ч; спавн в 150–450 м по дорожной дистанции, ноги 200–500 м по OSRM foot (`OSRM_URL`; при недоступности — straight-line fallback), пауза 1–2 с в конце ноги, leash >600 м / respawn >1000 м.
* Радиус поимки 30 м; при поимке всех 5 сразу спавнится следующий батч (те же имена/цвета), `batch += 1`, `botsCaught` и очки накопительные. `distancePoints = floor(distanceMeters)`, `botPoints = 100 * botsCaught`, `score = distancePoints + botPoints`. Анти-читерских проверок скорости/точности нет; клиент присылает только координаты.
* Активная сессия одна на пользователя (partial unique index): повторный `POST /sessions` возвращает её (`200`); активная старше 6 ч без обновлений авто-финишируется (`USER_FINISHED`). `POST /finish` идемпотентен (хранит снимок результата и не дублирует статистику); при переданных координатах сначала обрабатывается финальная точка. Игра не создаёт прогулок/истории.
* `GET /leaderboard`: только `gamesPlayed > 0`, порядок `totalScore desc, botsCaught desc, updatedAt asc, userId asc`; `me` — строка текущего пользователя или отсутствует; лимит 1..100 (default 50). Профиль без игр: нули, `rank` отсутствует.

Чат маршрута (доступен владельцу и участникам):

```json
// GET /api/v1/routes/1/messages?afterId=0&limit=50 -> 200
{"items":[{"id":1,"routeId":1,"senderId":2,"senderName":"bob","message":"Привет","createdAt":"2026-05-01T09:00:00Z"}],"hasMore":false}

// POST /api/v1/routes/1/messages  {"clientId":"<uuid>","message":"Привет"} -> 201 (новое) / 200 (повтор clientId)
{"id":1,"routeId":1,"senderId":2,"senderName":"bob","message":"Привет","clientId":"<uuid>","createdAt":"2026-05-01T09:00:00Z"}

// DELETE /api/v1/routes/1/messages/1 -> 204
```

* Список — по возрастанию `id`; `afterId` — эксклюзивный курсор polling (`id > afterId`), `limit` 1..100 (по умолчанию 50), `hasMore` — есть ли ещё страница.
* `message` 1..2000 символов после `trim`; `clientId` — необязательный UUID-ключ идемпотентности.
* Повтор того же `clientId` тем же отправителем на том же маршруте → `200` с существующим сообщением и тем же `id`, без дубля. Чужой `clientId`, другой маршрут или уже удалённое сообщение → `409 client_id_conflict`.
* Доступ: владелец маршрута или участник, иначе `403`; нет/удалён маршрут → `404`.
* Удаление — soft delete (`deleted_at`), доступно отправителю (даже если он вышел из маршрута) или владельцу маршрута, иначе `403`; неизвестный/чужой/повторно удалённый id → `404`.
* `senderName` берётся из `users`; если автор удалён (`sender_id = NULL`), поля `senderId`/`senderName` не отдаются.

Read-статусы чата (JWT, курсор `chat_reads` из Flyway V4):

```json
// GET /api/v1/chat/unread -> 200
{"items":[{"routeId":1,"unreadCount":2}],"total":2}

// POST /api/v1/routes/1/read  {"lastMessageId":42} -> 200
{"routeId":1,"lastReadId":42}
```

* `GET /api/v1/chat/unread` — по всем активным маршрутам, где пользователь владелец или участник (`walk_participants`). Непрочитанные = не удалённые сообщения с `id > last_read_id` (0, если отметки ещё нет), у которых `sender_id != userId`; свои и soft-deleted сообщения не считаются, сообщения удалённых авторов (`sender_id IS NULL`) считаются непрочитанными. Возвращаются только маршруты с `unreadCount > 0` (отсортированы по `routeId`), `total` — сумма счётчиков. Если маршрута нет в `items`, его счётчик равен 0; после `POST /read` до последнего id запись просто исчезает из списка. Удалённые маршруты и маршруты, из которых пользователь вышел, не учитываются.
* `POST /api/v1/routes/{id}/read` — `lastMessageId` обязателен, `>= 0`; upsert `chat_reads` по `(user_id, route_id)`. Курсор монотонный: равное или меньшее значение не уменьшает `last_read_id` (и не обновляет `updated_at`), поэтому вызов идемпотентен. Ответ `200` `{routeId, lastReadId}` содержит фактически сохранённый курсор. `400 validation_error` — нет/невалидный `lastMessageId` (валидация тела выполняется до проверки маршрута); `403` — не владелец/участник; `404` — нет/удалён маршрут. Доступ — владелец или участник, как у чтения чата.
* Хранение: `chat_reads(user_id, route_id, last_read_id BIGINT NOT NULL DEFAULT 0, updated_at TIMESTAMPTZ)`, `PRIMARY KEY (user_id, route_id)`, FK на `users`/`routes` с `ON DELETE CASCADE`.

WebSocket-лента чата (`ChatHub`, in-process) — две точки входа с одинаковым форматом событий:

```text
# лента одного маршрута (владелец или участник)
GET /api/v1/routes/{id}/chat/ws

# лента всех маршрутов пользователя (владелец или участник в каждом)
GET /api/v1/chat/ws

Authorization: Bearer <JWT>          # предпочтительно
# или для клиентов без header на upgrade:
GET /api/v1/chat/ws?token=<JWT>
```

* `GET /api/v1/routes/{id}/chat/ws` — события только этого маршрута. Доступ — тот же, что у REST-чата, и проверяется **до** upgrade: нет/битый/истёкший токен → `401`, не участник → `403`, нет/удалён маршрут → `404` (обычный JSON `{error,message}`).
* `GET /api/v1/chat/ws` — события **всех** маршрутов, где пользователь `owner` или `walk_participants`. На handshake проверяется только JWT (`401` без/с битым токеном), поэтому подключиться можно до того, как клиент узнал список маршрутов. Набор маршрутов **не кэшируется навсегда**: на каждый broadcast сервер заново читает владельца и участников маршрута, так что join/leave начинает действовать со следующего события без переподключения. `routeId` всегда есть в событии (`message.routeId` или `deleted.routeId`).
* Оба сокета — только server → client: сообщения по-прежнему отправляются через `POST /api/v1/routes/{id}/messages`, после чего сервер рассылает событие. Входящие кадры клиента игнорируются.
* Рассылка не блокирует REST-обработчик: `POST`/`DELETE` отвечают сразу, fan-out идёт в отдельной корутине на `Dispatchers.IO`, отправка каждому сокету ограничена таймаутом и выполняется параллельно. «Мёртвые» сессии удаляются из `ChatHub`.
* Отправитель тоже получает своё событие — на всех своих сокетах, включая другие устройства. Сервер не пытается угадать «свой» сокет: клиент дедуплицирует по `message.id`/`clientId` (событие с уже известным id можно игнорировать).
* Heartbeat: Ktor `WebSockets` шлёт ping каждые 15 с; клиент, не ответивший за 30 с, отключается. При закрытии/ошибке сессия удаляется из `ChatHub`, «мёртвые» сессии вычищаются и при неудачной отправке.
* Токен не логируется: `CallLogging` пишет только path без query.

События:

```json
// новое сообщение (тот же DTO, что возвращает POST /messages)
{"type":"message","message":{"id":1,"routeId":1,"senderId":2,"senderName":"bob","message":"Привет","clientId":"<uuid>","createdAt":"2026-05-01T09:00:00Z"}}

// сообщение удалено (после успешного DELETE /messages/{messageId})
{"type":"deleted","routeId":1,"messageId":1}
```

* `message` broadcast-ится только при создании нового сообщения (`201`); идемпотентный повтор `clientId` (`200`) событие не дублирует. `clientId`, `senderId`, `senderName` могут отсутствовать.
* `deleted` уходит после успешного soft delete.
* `GET /api/v1/chat/ws` получает те же два события по каждому доступному маршруту; отличий в формате нет, различать маршруты нужно по `routeId`.
* После переподключения клиент догоняет пропущенные сообщения обычным `GET /api/v1/routes/{id}/messages?afterId=<последний id>` (по каждому маршруту отдельно).
* Стоимость: при наличии хотя бы одного user-сокета каждый broadcast делает один SQL-запрос аудитории маршрута (владелец + `walk_participants`); без user-сокетов запросов нет. Кэш сознательно не используется, чтобы join/leave применялись мгновенно; при росте нагрузки — TTL-кэш с инвалидацией на join/leave.
* За reverse proxy нужно разрешить проброс заголовков `Upgrade`/`Connection` (обычно достаточно `proxy_set_header Upgrade $http_upgrade;`).
* **Ограничение:** реестр сессий и расчёт аудитории живут в памяти/БД одного процесса. При нескольких инстансах backend сообщение, созданное на инстансе A, не получит клиент, подключённый к B — для этого нужен внешний pub/sub (Redis, NATS), который доставляет событие во все инстансы, а каждый инстанс рассылает его своим user-сессиям. В одном процессе ограничение не проявляется.

RuStore Push для сообщений чата (killed process):

```text
POST   /api/v1/push/tokens   {"token":"<device push token>","platform":"RUSTORE"}  -> 201 (новый) / 200 (обновлён/переназначен) {"ok":true}
DELETE /api/v1/push/tokens   {"token":"<device push token>"}                       -> 204
GET    /api/v1/push/tokens                                                        -> 200 {"count":1,"items":[{"id":1,"token":"...","platform":"RUSTORE","createdAt":"...","updatedAt":"..."}]}
```

* Все три эндпоинта требуют JWT; `GET` и `DELETE` видят только токены текущего пользователя (чужой токен удалить нельзя — ответ всё равно `204`, без раскрытия). `token` — 1..4096 символов после `trim`; `platform` необязателен, по умолчанию/в верхнем регистре `RUSTORE`, допустимы `A-Z0-9_` до 32 символов.
* `push_tokens.token` глобально `UNIQUE`: если на устройстве вошёл другой аккаунт и зарегистрировал тот же токен, строка **переназначается** новому `user_id` (дубля нет, старый владелец перестаёт получать push).
* На **новое** сообщение чата (`POST /messages`, `201`, `created=true`) `ChatPushNotifier` берёт актуальную аудиторию маршрута (владелец + `walk_participants`), исключает отправителя, выбирает токены `platform = RUSTORE` (один токен — один владелец) и отправляет каждому. Идемпотентный повтор `clientId` (`200`) и soft delete push не отправляют.
* `title` = `senderName` (`<=100`), `body` = `<routeTitle>: <message>`; если у маршрута пустой заголовок — просто `<message>` (`<=500`). Управляющие символы заменяются пробелами, переводы строк схлопываются, лишние пробелы обрезаются.
* Отправка асинхронная (`Dispatchers.IO`), ответ `POST /messages` её не ждёт; ошибка push не влияет на чат. Запрос в RuStore:

```http
POST https://vkpns.rustore.ru/v1/projects/{projectId}/messages:send
Authorization: Bearer {RUSTORE_PUSH_SERVICE_TOKEN}
Content-Type: application/json

{"message":{"token":"...","notification":{"title":"<sender>","body":"<text>"},"android":{"ttl":"604800s","notification":{"channel_id":"chat_messages","click_action":"walktogether://chat/{routeId}?title=...","click_action_type":1}}}}
```

`click_action` открывает конкретный чат (deep link). TLS-клиент использует системный
trust store + HARICA TLS RSA Root CA 2021 (`resources/push/harica-root.pem`):
Ktor CIO не доверял сертификату `vkpns.rustore.ru`.

* `404` или тело с `NOT_FOUND` → невалидный токен удаляется из `push_tokens`. `401/403/429/5xx` и сетевые ошибки → только лог, токен и чат не затрагиваются.
* **Ограничение:** FCM не используется — push получает только приложение **RuStore**, установленное на устройстве (у кого нет RuStore/токена — получат сообщение через polling/WebSocket). Доставка best-effort, без очереди и ретраев: если процесс завершится между `201` и отправкой, push может потеряться, но сообщение останется в БД и чате.

Инвайты (короткие коды, создаёт только владелец маршрута):

```json
// POST /api/v1/routes/1/invites  {"expiresInHours":24,"maxUses":10} -> 201 (новый) / 200 (активный уже есть)
{"code":"K7M4PQ2X","routeId":1,"expiresAt":"2026-05-02T09:00:00Z","maxUses":10,"uses":0}

// GET /api/v1/invites/K7M4PQ2X -> 200; 404 если код не найден/истёк/исчерпан/маршрут удалён
{"code":"K7M4PQ2X","routeId":1,"routeTitle":"Прогулка","creatorName":"alice","expiresAt":"2026-05-02T09:00:00Z","maxUses":10,"uses":0,"route":{"id":1,"...":"..."}}

// POST /api/v1/invites/K7M4PQ2X/accept -> 201 (первый раз) / 200 (уже участник)
{"code":"K7M4PQ2X","routeId":1,"userId":2,"userName":"bob","joinedAt":"2026-05-01T09:00:00Z","uses":1,"maxUses":10,"currentParticipants":1,"maxParticipants":5,"alreadyParticipant":false}
```

* Код — 8 символов `SecureRandom` из алфавита без похожих `0/O/1/I`; коллизии ретраятся (в БД `invites.code UNIQUE`).
* `expiresInHours` 1..168 (по умолчанию 24), `maxUses` 1..100 (по умолчанию 10).
* Создание идемпотентно: пока код активен (не истёк, `uses < maxUses`), повторный `POST` возвращает его же.
* Повторный accept не увеличивает `uses`; инкремент и вставка в `walk_participants` идут в одной транзакции.
* Чужой маршрут → `403`, отсутствующий/удалённый → `404`, конфликты → `409 invite_expired` / `invite_exhausted` / `route_full`.

Медиа пользователя (JWT; Flyway V5 `user_media`; файлы — на диске в `MEDIA_ROOT`):

```text
POST /api/v1/media   multipart/form-data:
  file      (обязателен)  — бинарное содержимое фото/видео
  kind      ?             — PHOTO | VIDEO; если нет — определяется по MIME файла
  routeId   ?             — привязка к маршруту (маршрут должен принадлежать пользователю)
  walkId    ?             — привязка к прогулке (прогулка должна принадлежать пользователю)
  latitude  ?             — вместе с longitude, [-90..90]
  longitude ?             — вместе с latitude, [-180..180]
-> 201 MediaDto

{"id":1,"kind":"PHOTO","routeId":10,"walkId":null,"url":"/api/v1/media/1/content",
 "mimeType":"image/jpeg","sizeBytes":12345,"latitude":55.75,"longitude":37.61,
 "createdAt":"2026-05-01T09:00:00Z"}

GET /api/v1/media?routeId=10&walkId=5 -> 200 {"items":[MediaDto, ...]}  // только свои, новые первыми
GET /api/v1/media/{id}/content        -> 200 файл (Content-Type, Content-Disposition: inline)
DELETE /api/v1/media/{id}             -> 204
```

* Имя таблицы — **`user_media`** (не `media`). Бинарь в БД не хранится: `storage_path` — относительный путь `{userId}/{uuid}.{ext}` от `MEDIA_ROOT` (по умолчанию `./data/media`), поэтому корень можно перенести без переписывания строк. Каталоги создаются при первой загрузке (лениво).
* Имя файла генерируется сервером (`UUID`), расширение — из whitelist MIME (иначе `bin`), исходное имя файла клиента игнорируется. На чтении/удалении путь нормализуется и проверяется, что он остаётся внутри `MEDIA_ROOT` — path traversal невозможен.
* Доступ: загрузка с `routeId`/`walkId` разрешена только владельцу соответствующего маршрута/прогулки (участники маршрута — нет). Существующий чужой ресурс → `403`, отсутствующий/удалённый → `404`. Список, содержимое и удаление — только владелец медиа (чужое → `403`, нет/удалено → `404`).
* Типы: `kind` (без учёта регистра) `PHOTO`/`VIDEO`; без `kind` — `image/*` → `PHOTO`, `video/*` → `VIDEO`. Принимается whitelist фото (`image/jpeg`, `image/jpg`, `image/png`, `image/webp`, `image/gif`, `image/heic`, `image/heif`, `image/avif`, `image/bmp`, `image/tiff`) и видео (`video/mp4`, `video/quicktime`, `video/webm`, `video/3gpp`, `video/3gpp2`, `video/x-matroska`, `video/mpeg`, `video/x-msvideo`, `video/x-m4v`); с явным `kind` допускается `application/octet-stream`. Остальные типы (включая `image/svg+xml`) → `400 validation_error`. MIME из part-заголовка `Content-Type`.
* Лимиты: фото ≤ **25 МиБ** (25*1024*1024), видео ≤ **200 МиБ** (200*1024*1024). Сначала ранний `413` по `Content-Length`, если он больше max-лимита + 64 КиБ (запас на multipart-обрамление), затем точный подсчёт байт при потоковой записи файла. Поле `kind` может прийти после `file`: пока тип не известен, поток ограничивается большим лимитом, после разбора полей применяется лимит конкретного `kind`. Файл не буферизуется целиком в памяти; при любой ошибке временный/перемещённый файл и строка не остаются. Пустой файл → `400`, превышение → `413 payload_too_large`.
* `GET .../content`: `Content-Type` = сохранённый MIME (или `application/octet-stream`), `Content-Disposition: inline; filename="media-{id}.{ext}"`. Если строки нет/удалена или файл отсутствует на диске → `404`.
* `DELETE`: soft delete строки (`deleted_at = now()`) **и** удаление файла с диска. Повторное удаление/неизвестный id → `404`. Если файл уже отсутствует — строка всё равно soft-delete; ошибка удаления файла логируется только по `id` (без пути и содержимого).
* Список: только `deleted_at IS NULL`, сортировка `id DESC`; пагинации нет (MVP). Поля `routeId`/`walkId`/`latitude`/`longitude`/`mimeType` отсутствуют в JSON, если `NULL`. Удаление маршрута/прогулки обнуляет связь (`ON DELETE SET NULL`), само медиа остаётся у владельца.
* Технические ограничения: нет транскодирования/миниатюр; при удалении пользователя строки удаляются каскадом, но файлы на диске автоматически не чистятся (нужен фоновый GC); несколько инстансов должны использовать общий `MEDIA_ROOT` (или объектное хранилище).

### Коды ошибок

| HTTP | `error` | Когда |
|---|---|---|
| 400 | `validation_error` | невалидные поля или тело запроса |
| 401 | `unauthorized` / `invalid_credentials` | нет токена / неверные креды |
| 404 | `not_found` | пользователь/ресурс не найден |
| 409 | `email_already_exists` | дубликат email |
| 409 | `route_full` | в маршруте нет свободных мест (`currentParticipants >= maxParticipants`) |
| 409 | `invite_expired` | срок действия инвайта истёк |
| 409 | `invite_exhausted` | исчерпан лимит использований инвайта (`uses >= maxUses`) |
| 409 | `client_id_conflict` | `clientId` уже занят другим сообщением/отправителем/маршрутом |
| 413 | `payload_too_large` | медиа больше лимита (фото 25 МиБ / видео 200 МиБ) |
| 500 | `internal_error` | внутренняя ошибка (стектрейс не отдаётся, пишется в лог) |

---

## 🧪 Тесты

```bash
./gradlew test
```

Тесты не требуют БД (255 тестов): `PasswordHasher`, `JwtService` (генерация/валидация/истёкший токен/чужой секрет), `AppConfig` (fail-fast, push выключен по умолчанию, `MEDIA_ROOT`), `AuthValidation`, `AuthService` на in-memory репозитории и Ktor-тесты API (`/health`, `/auth/*`, `/api/v1/routes`, `/api/v1/walks`, участники маршрута, инвайты, чат маршрута, push-токены, медиа) через `testApplication`. WebSocket покрыт юнит-тестами `ChatHub` (fan-out по маршруту и по user-сессиям, отсутствие дублей, stranger, актуальная аудитория без кэша, удаление мёртвых сессий, JSON-формат), `ChatWebSocketAuth` (header/query/token-ошибки), `ChatService.ensureAccess` и интеграционными тестами с `ktor-client-websockets` (broadcast по маршруту и по всем маршрутам пользователя, отсутствие дубля при replay, deleted, отказы). Push покрыт тестами токенов (upsert/переназначение/удаление/валидация/401), `RuStorePushSender` (точный payload/URL/Bearer, disabled no-op, `404`/`NOT_FOUND`, `401/403/429/5xx`, сетевые исключения, санитайз длины), `ChatPushNotifier` (аудитория без отправителя, префикс маршрута, удаление невалидного токена, изоляция ошибок) и интеграцией «сообщение чата → push» (replay/delete не шлют). Новые сценарии: PATCH/DELETE прогулки (trim/no-op/очистка title, валидация 121 символа, 403/404, soft delete и исчезновение из истории), `GET /walks/{id}/track-points` (порядок по `seq`, `recordedAt`/`accuracy`, пустой трек, owner-only), а также unread/read чата (свои/удалённые/чужие сообщения, сумма по маршрутам, выход из маршрута и удаление маршрута, идемпотентность и монотонность курсора, 400/403/404/401). Медиа покрыто in-memory репозиторием и temp-каталогом: загрузка фото/видео (определение `kind` по MIME, явный `kind`, generic MIME), привязка к своим/чужим/несуществующим маршруту и прогулке, список с фильтрами и изоляцией пользователей, скачивание (Content-Type/`inline`, owner-only, отсутствующий файл), soft delete + удаление файла, лимиты по видам (включая `kind` после `file`), ранний `413` по `Content-Length`, валидация координат/полей/пустого файла, защита путей в `MediaStorage`. In-memory репозитории повторяют семантику БД: unique-ключи, soft delete и пересчёт `currentParticipants` при join/leave. Добавлены тесты `TrackQualityCalculatorTest` (5), `GET /walks/{id}/quality` в `WalkApiTest` (2), map matching: `WalkMapMatchingPlannerTest` (5), `OsrmFootMapMatcherTest` (6), `GET /walks/{id}/matched-track` в `WalkApiTest` (3) и `OSRM_URL` в `AppConfigTest` (1).

Полная сборка: `./gradlew build`.

---

## 🔐 Безопасность

* Пароли — BCrypt (cost 12), проверка длины ≤ 72 байт; хеш никогда не сериализуется в ответ.
* JWT — HMAC256, секрет только из env; проверяются `iss`, `aud`, `exp`, claim `userId` (Long).
* Единый JSON-контракт ошибок, без стектрейсов и внутренних текстов.
* Email нормализуется (`trim` + `lowercase`), уникальный индекс `lower(email)`.
* Дубликат email → `409`, а не `400`, что не даёт клиенту путать конфликт с валидацией.
* Логи запросов — без заголовков/query-строк, секреты не логируются (включая `RUSTORE_PUSH_SERVICE_TOKEN` и push-токены).
* Push-токены: `GET/DELETE /api/v1/push/tokens` работают только со своими строками; токен передаётся в теле, а не в URL.
* Медиа: файлы отдаются только владельцу; имена генерируются сервером (UUID), исходное имя клиента не используется, путь проверяется на выход за `MEDIA_ROOT`; MIME — whitelist; размер ограничен при потоковой записи; содержимое файлов и пути не логируются (в логах только `id`).
* CORS настроен (для Android не нужен, для web-клиентов — да); перед публичным деплоем ограничьте `anyHost()`.
* Скомпрометированные ранее значения (JWT-секрет, пароль БД из истории git) считаются недействительными — их нужно ротировать и вычистить из истории (`git filter-repo`).

---

## 🛣 Планы развития

* [x] Вынос секретов в env и fail-fast
* [x] Flyway-миграции и доменная схема (маршруты, прогулки, участники, треки, чат, уведомления, инвайты)
* [x] Единый JSON-контракт ошибок, `/health`, валидация, тесты
* [ ] Refresh-токены и отзыв сессий
* [ ] Верификация email
* [x] CRUD-эндпоинты домена: `/api/v1/routes` (+ points), `/api/v1/walks` (+ track-points:batch)
* [x] Участники маршрута: join/leave/participants (идемпотентно, лимит мест `409 route_full`)
* [x] Инвайты: короткие коды, превью, идемпотентный accept (`409 invite_expired`/`invite_exhausted`/`route_full`)
* [x] Чат маршрута: polling-лента, отправка с идемпотентным `clientId`, soft delete
* [x] Read-статусы чата: `GET /api/v1/chat/unread`, `POST /api/v1/routes/{id}/read`, Flyway V4 `chat_reads`
* [x] WebSocket-лента чата: JWT в header/`?token=`, broadcast новых сообщений и удалений (по маршруту и по всем маршрутам пользователя)
* [x] RuStore Push для новых сообщений чата (токены устройств, FCM не используется)
* [x] История прогулок для pull-клиента: PATCH title, soft delete, `GET /walks/{id}/track-points`
* [x] Медиа пользователя: загрузка фото/видео (multipart), список, owner-only скачивание, soft delete (Flyway V5 `user_media`, файлы в `MEDIA_ROOT`)
* [x] Лента «Места»: `GET /api/v1/places/feed` (JWT) — 47 мест Санкт-Петербурга, 5 маршрутов и 5 подборок для встреч из `resources/places/feed.json`; обложки `GET /place-images/{slug}.jpg` без JWT; фото Wikimedia Commons с атрибуцией
* [x] Серверный профиль: `GET/PUT /api/v1/profile` (JWT, владелец) — имя, пол (`MALE`/`FEMALE`/`OTHER`/null), день и месяц рождения + необязательный год, «О себе» (≤300), интересы; `age` и `zodiac` вычисляются, возрастных ограничений нет (валидны все реальные даты не в будущем). `GET/PUT /api/v1/profile/avatar` — JPEG ≤1 МБ в base64, `avatarUpdatedAt` для синхронизации; таблицы `users` (+5 nullable-колонок), `user_interests`, `user_avatars`; email и `emailVerified` только для чтения до отдельного flow подтверждения почты
* [x] Почта: `POST /api/v1/profile/email/{verify,change}/{request,confirm}` (JWT) — 6-значный код по SMTP (Yandex/Mail.ru, env `MAIL_*`), соль+SHA-256 в `email_verification_codes` (V8), TTL 10 минут, повтор через 60 с, 5 попыток; смена почты требует текущий пароль и подтверждения нового адреса; `users.email` меняется только после кода
* [ ] Уведомления
* [ ] Rate limiting на `/auth/*`

---

## 👨‍💻 Автор

Проект разрабатывается в рамках pet-проекта **Walking Together** 🚶‍♂️
