-- V27: сохранённые маршруты аккаунта (единый список на всех устройствах).
CREATE TABLE user_saved_routes (
    user_id  BIGINT NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    route_id BIGINT NOT NULL REFERENCES routes (id) ON DELETE CASCADE,
    saved_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (user_id, route_id)
);

CREATE INDEX idx_user_saved_routes_user ON user_saved_routes (user_id, saved_at DESC);
