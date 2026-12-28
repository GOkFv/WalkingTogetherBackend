-- V28: пользовательские события (разовые и еженедельные) и их участники.
CREATE TABLE events (
    id               BIGSERIAL PRIMARY KEY,
    creator_id       BIGINT NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    title            VARCHAR(120) NOT NULL,
    description      VARCHAR(1000),
    location_name    VARCHAR(200),
    latitude         DOUBLE PRECISION,
    longitude        DOUBLE PRECISION,
    starts_at        TIMESTAMPTZ NOT NULL,
    duration_minutes INTEGER NOT NULL DEFAULT 120
        CHECK (duration_minutes BETWEEN 15 AND 1440),
    recurrence       VARCHAR(16) NOT NULL DEFAULT 'NONE'
        CHECK (recurrence IN ('NONE', 'WEEKLY')),
    recurrence_until TIMESTAMPTZ,
    created_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    canceled_at      TIMESTAMPTZ
);

CREATE INDEX idx_events_active_starts ON events (starts_at) WHERE canceled_at IS NULL;
CREATE INDEX idx_events_creator ON events (creator_id);

DROP TRIGGER IF EXISTS events_set_updated_at ON events;
CREATE TRIGGER events_set_updated_at
    BEFORE UPDATE ON events
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE TABLE event_participants (
    event_id  BIGINT NOT NULL REFERENCES events (id) ON DELETE CASCADE,
    user_id   BIGINT NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    joined_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (event_id, user_id)
);

CREATE INDEX idx_event_participants_user ON event_participants (user_id);
