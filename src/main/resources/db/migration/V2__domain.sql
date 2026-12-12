-- V2: доводим users до целевой схемы и создаём доменные таблицы.
-- Все DDL идемпотентны (IF NOT EXISTS / DROP TRIGGER IF EXISTS), чтобы скрипт
-- одинаково работал и после baseline на существующей таблице users,
-- и после baseline на схеме с остатками объектов (функции/последовательности).

-- ===========================================================================
-- 1. users: недостающие колонки, переименование password -> password_hash,
--    BIGINT id для совместимости с клиентским Long.
-- ===========================================================================

-- Страховка на случай baseline без V1: таблицы может не быть.
CREATE TABLE IF NOT EXISTS users (
    id             BIGSERIAL PRIMARY KEY,
    email          VARCHAR(255) NOT NULL UNIQUE,
    password_hash  VARCHAR(255) NOT NULL,
    username       VARCHAR(50)  NOT NULL,
    email_verified BOOLEAN      NOT NULL DEFAULT false,
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at     TIMESTAMPTZ  NOT NULL DEFAULT now()
);

ALTER TABLE users ADD COLUMN IF NOT EXISTS email_verified BOOLEAN NOT NULL DEFAULT false;
ALTER TABLE users ADD COLUMN IF NOT EXISTS created_at TIMESTAMPTZ NOT NULL DEFAULT now();
ALTER TABLE users ADD COLUMN IF NOT EXISTS updated_at TIMESTAMPTZ NOT NULL DEFAULT now();

DO $$
BEGIN
    IF EXISTS (
        SELECT 1 FROM information_schema.columns
        WHERE table_schema = 'public' AND table_name = 'users' AND column_name = 'password'
    ) AND NOT EXISTS (
        SELECT 1 FROM information_schema.columns
        WHERE table_schema = 'public' AND table_name = 'users' AND column_name = 'password_hash'
    ) THEN
        ALTER TABLE users RENAME COLUMN password TO password_hash;
    END IF;
END $$;

DO $$
BEGIN
    IF EXISTS (
        SELECT 1 FROM information_schema.columns
        WHERE table_schema = 'public' AND table_name = 'users'
          AND column_name = 'id' AND data_type = 'integer'
    ) THEN
        ALTER TABLE users ALTER COLUMN id TYPE BIGINT;
    END IF;
END $$;

-- Регистронезависимая уникальность email (приложение нормализует email в lower-case,
-- индекс страхует legacy-данные).
CREATE UNIQUE INDEX IF NOT EXISTS users_email_lower_uq ON users (lower(email));

-- ===========================================================================
-- 2. routes
-- ===========================================================================

CREATE TABLE IF NOT EXISTS routes (
    id                   BIGSERIAL PRIMARY KEY,
    client_id            UUID UNIQUE,
    creator_id           BIGINT      NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    title                VARCHAR(120) NOT NULL DEFAULT '',
    description          TEXT,
    city                 VARCHAR(120),
    type                 VARCHAR(32)  NOT NULL DEFAULT 'walking',
    difficulty           VARCHAR(16)  NOT NULL DEFAULT 'easy',
    starts_at            TIMESTAMPTZ,
    max_participants     INTEGER      NOT NULL DEFAULT 10,
    current_participants INTEGER      NOT NULL DEFAULT 0,
    status               VARCHAR(16)  NOT NULL DEFAULT 'ACTIVE',
    interests            TEXT,
    created_at           TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at           TIMESTAMPTZ  NOT NULL DEFAULT now(),
    deleted_at           TIMESTAMPTZ,
    version              INTEGER      NOT NULL DEFAULT 1
);

CREATE INDEX IF NOT EXISTS routes_creator_idx ON routes (creator_id);
CREATE INDEX IF NOT EXISTS routes_feed_idx ON routes (status, starts_at) WHERE deleted_at IS NULL;
CREATE INDEX IF NOT EXISTS routes_city_idx ON routes (city) WHERE deleted_at IS NULL;

COMMENT ON COLUMN routes.interests IS 'Теги интересов через разделитель (совместимо с клиентом, напр. "A|B")';

-- ===========================================================================
-- 3. route_points
-- ===========================================================================

CREATE TABLE IF NOT EXISTS route_points (
    id         BIGSERIAL PRIMARY KEY,
    route_id   BIGINT      NOT NULL REFERENCES routes (id) ON DELETE CASCADE,
    seq        INTEGER     NOT NULL,
    latitude   DOUBLE PRECISION NOT NULL,
    longitude  DOUBLE PRECISION NOT NULL,
    kind       VARCHAR(16) NOT NULL DEFAULT 'mid',
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    version    INTEGER     NOT NULL DEFAULT 1,
    CONSTRAINT route_points_route_seq_uq UNIQUE (route_id, seq)
);

-- ===========================================================================
-- 4. walks
-- ===========================================================================

CREATE TABLE IF NOT EXISTS walks (
    id            BIGSERIAL PRIMARY KEY,
    client_id     UUID UNIQUE,
    user_id       BIGINT      NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    route_id      BIGINT      REFERENCES routes (id) ON DELETE SET NULL,
    mode          VARCHAR(16) NOT NULL DEFAULT 'WALK',
    status        VARCHAR(16) NOT NULL DEFAULT 'IN_PROGRESS',
    title         VARCHAR(120),
    started_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    finished_at   TIMESTAMPTZ,
    distance_km   DOUBLE PRECISION NOT NULL DEFAULT 0,
    avg_speed_kmh DOUBLE PRECISION,
    created_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted_at    TIMESTAMPTZ,
    version       INTEGER     NOT NULL DEFAULT 1
);

CREATE INDEX IF NOT EXISTS walks_user_idx ON walks (user_id, started_at DESC) WHERE deleted_at IS NULL;
CREATE INDEX IF NOT EXISTS walks_route_idx ON walks (route_id) WHERE route_id IS NOT NULL;

-- ===========================================================================
-- 5. walk_participants
-- ===========================================================================

CREATE TABLE IF NOT EXISTS walk_participants (
    id         BIGSERIAL PRIMARY KEY,
    route_id   BIGINT      NOT NULL REFERENCES routes (id) ON DELETE CASCADE,
    user_id    BIGINT      NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    client_id  UUID UNIQUE,
    joined_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    version    INTEGER     NOT NULL DEFAULT 1,
    CONSTRAINT walk_participants_route_user_uq UNIQUE (route_id, user_id)
);

CREATE INDEX IF NOT EXISTS walk_participants_user_idx ON walk_participants (user_id);

-- ===========================================================================
-- 6. walk_track_points (append-only, высокий объём)
-- ===========================================================================

CREATE TABLE IF NOT EXISTS walk_track_points (
    id          BIGSERIAL PRIMARY KEY,
    walk_id     BIGINT      NOT NULL REFERENCES walks (id) ON DELETE CASCADE,
    seq         INTEGER     NOT NULL,
    latitude    DOUBLE PRECISION NOT NULL,
    longitude   DOUBLE PRECISION NOT NULL,
    recorded_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    accuracy    DOUBLE PRECISION,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT walk_track_points_walk_seq_uq UNIQUE (walk_id, seq)
);

CREATE INDEX IF NOT EXISTS walk_track_points_walk_time_idx
    ON walk_track_points (walk_id, recorded_at);

-- ===========================================================================
-- 7. chat_messages
-- ===========================================================================

CREATE TABLE IF NOT EXISTS chat_messages (
    id         BIGSERIAL PRIMARY KEY,
    client_id  UUID UNIQUE,
    route_id   BIGINT      REFERENCES routes (id) ON DELETE CASCADE,
    sender_id  BIGINT      REFERENCES users (id) ON DELETE SET NULL,
    message    TEXT        NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted_at TIMESTAMPTZ,
    version    INTEGER     NOT NULL DEFAULT 1
);

CREATE INDEX IF NOT EXISTS chat_messages_route_idx
    ON chat_messages (route_id, created_at) WHERE deleted_at IS NULL;
CREATE INDEX IF NOT EXISTS chat_messages_sender_idx ON chat_messages (sender_id);

-- ===========================================================================
-- 8. notifications
-- ===========================================================================

CREATE TABLE IF NOT EXISTS notifications (
    id           BIGSERIAL PRIMARY KEY,
    recipient_id BIGINT      NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    type         VARCHAR(32) NOT NULL,
    title        VARCHAR(255) NOT NULL DEFAULT '',
    payload      JSONB       NOT NULL DEFAULT '{}'::jsonb,
    read_at      TIMESTAMPTZ,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS notifications_recipient_idx
    ON notifications (recipient_id, created_at DESC);
CREATE INDEX IF NOT EXISTS notifications_unread_idx
    ON notifications (recipient_id) WHERE read_at IS NULL;

-- ===========================================================================
-- 9. invites
-- ===========================================================================

CREATE TABLE IF NOT EXISTS invites (
    id         BIGSERIAL PRIMARY KEY,
    code       VARCHAR(64) NOT NULL UNIQUE,
    route_id   BIGINT      NOT NULL REFERENCES routes (id) ON DELETE CASCADE,
    created_by BIGINT      NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    expires_at TIMESTAMPTZ,
    max_uses   INTEGER     NOT NULL DEFAULT 0,
    uses       INTEGER     NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS invites_route_idx ON invites (route_id);

-- ===========================================================================
-- 10. Триггеры updated_at
-- ===========================================================================

CREATE OR REPLACE FUNCTION set_updated_at()
RETURNS TRIGGER
LANGUAGE plpgsql
AS $$
BEGIN
    NEW.updated_at := now();
    RETURN NEW;
END;
$$;

DROP TRIGGER IF EXISTS users_set_updated_at ON users;
CREATE TRIGGER users_set_updated_at
    BEFORE UPDATE ON users
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

DROP TRIGGER IF EXISTS routes_set_updated_at ON routes;
CREATE TRIGGER routes_set_updated_at
    BEFORE UPDATE ON routes
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

DROP TRIGGER IF EXISTS walks_set_updated_at ON walks;
CREATE TRIGGER walks_set_updated_at
    BEFORE UPDATE ON walks
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- ===========================================================================
-- 11. Триггеры пересчёта routes.current_participants
-- ===========================================================================

CREATE OR REPLACE FUNCTION sync_route_participants()
RETURNS TRIGGER
LANGUAGE plpgsql
AS $$
BEGIN
    IF TG_OP = 'INSERT' THEN
        UPDATE routes
           SET current_participants = (
               SELECT count(*) FROM walk_participants WHERE route_id = NEW.route_id
           )
         WHERE id = NEW.route_id;
        RETURN NEW;
    ELSIF TG_OP = 'DELETE' THEN
        UPDATE routes
           SET current_participants = (
               SELECT count(*) FROM walk_participants WHERE route_id = OLD.route_id
           )
         WHERE id = OLD.route_id;
        RETURN OLD;
    END IF;
    RETURN NULL;
END;
$$;

DROP TRIGGER IF EXISTS walk_participants_count_ins ON walk_participants;
CREATE TRIGGER walk_participants_count_ins
    AFTER INSERT ON walk_participants
    FOR EACH ROW EXECUTE FUNCTION sync_route_participants();

DROP TRIGGER IF EXISTS walk_participants_count_del ON walk_participants;
CREATE TRIGGER walk_participants_count_del
    AFTER DELETE ON walk_participants
    FOR EACH ROW EXECUTE FUNCTION sync_route_participants();
