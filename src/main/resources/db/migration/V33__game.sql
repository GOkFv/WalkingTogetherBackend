-- V33: игра «Погоня за монстрами».
-- Сессия игры не является прогулкой: walks/history не затрагиваются.
-- Позиции ботов пересчитываются сервером из времени и сохранённой геометрии
-- ноги (OSRM foot polyline в JSONB), поэтому активная сессия переживает рестарт.
CREATE TABLE game_sessions (
    id                BIGSERIAL PRIMARY KEY,
    user_id           BIGINT       NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    mode              VARCHAR(8)   NOT NULL CHECK (mode IN ('WALK', 'BIKE')),
    status            VARCHAR(16)  NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'FINISHED')),
    started_at        TIMESTAMPTZ  NOT NULL,
    finished_at       TIMESTAMPTZ,
    last_location_at  TIMESTAMPTZ,
    last_lat          DOUBLE PRECISION,
    last_lon          DOUBLE PRECISION,
    outside_since     TIMESTAMPTZ,
    distance_meters   DOUBLE PRECISION NOT NULL DEFAULT 0 CHECK (distance_meters >= 0),
    bots_caught       INTEGER      NOT NULL DEFAULT 0 CHECK (bots_caught >= 0),
    batch             INTEGER      NOT NULL DEFAULT 1 CHECK (batch >= 1),
    score             INTEGER      NOT NULL DEFAULT 0,
    finish_reason     VARCHAR(32)  CHECK (finish_reason IS NULL OR finish_reason IN ('USER_FINISHED', 'OUTSIDE_CITY')),
    -- Снимок GameResultDto на момент финиша: повторный finish возвращает его же
    -- и не добавляет статистику второй раз.
    result_json       JSONB,
    created_at        TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at        TIMESTAMPTZ  NOT NULL DEFAULT now()
);

-- Only one ACTIVE session per user (service also checks; index closes the race).
CREATE UNIQUE INDEX game_sessions_one_active_per_user
    ON game_sessions (user_id) WHERE status = 'ACTIVE';
CREATE INDEX idx_game_sessions_user_started ON game_sessions (user_id, started_at DESC);
CREATE INDEX idx_game_sessions_status ON game_sessions (status);

DROP TRIGGER IF EXISTS game_sessions_set_updated_at ON game_sessions;
CREATE TRIGGER game_sessions_set_updated_at
    BEFORE UPDATE ON game_sessions
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE TABLE game_bots (
    id                   BIGSERIAL PRIMARY KEY,
    session_id           BIGINT       NOT NULL REFERENCES game_sessions (id) ON DELETE CASCADE,
    batch                INTEGER      NOT NULL CHECK (batch >= 1),
    slot                 INTEGER      NOT NULL CHECK (slot BETWEEN 0 AND 4),
    name                 VARCHAR(64)  NOT NULL,
    color                VARCHAR(16)  NOT NULL,
    speed_kmh            DOUBLE PRECISION NOT NULL CHECK (speed_kmh > 0),
    latitude             DOUBLE PRECISION NOT NULL,
    longitude            DOUBLE PRECISION NOT NULL,
    -- JSON-массив точек [[lat, lon], ...] текущей ноги; NULL до первого плана.
    leg_geometry         JSONB,
    leg_distance_meters  DOUBLE PRECISION NOT NULL DEFAULT 0,
    leg_started_at       TIMESTAMPTZ,
    pause_until          TIMESTAMPTZ,
    caught_at            TIMESTAMPTZ,
    created_at           TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at           TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT game_bots_session_batch_slot_unique UNIQUE (session_id, batch, slot)
);

CREATE INDEX idx_game_bots_session_batch ON game_bots (session_id, batch);
CREATE INDEX idx_game_bots_session_active ON game_bots (session_id) WHERE caught_at IS NULL;

DROP TRIGGER IF EXISTS game_bots_set_updated_at ON game_bots;
CREATE TRIGGER game_bots_set_updated_at
    BEFORE UPDATE ON game_bots
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- Создаётся только при первом финише (upsert), не при старте/логине.
CREATE TABLE user_game_stats (
    user_id                BIGINT PRIMARY KEY REFERENCES users (id) ON DELETE CASCADE,
    total_score            BIGINT       NOT NULL DEFAULT 0,
    total_distance_meters  DOUBLE PRECISION NOT NULL DEFAULT 0,
    bots_caught            INTEGER      NOT NULL DEFAULT 0,
    games_played           INTEGER      NOT NULL DEFAULT 0,
    updated_at             TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE INDEX idx_user_game_stats_leaderboard
    ON user_game_stats (total_score DESC, bots_caught DESC, updated_at ASC, user_id ASC);
