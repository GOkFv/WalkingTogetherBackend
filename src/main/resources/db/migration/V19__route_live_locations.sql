-- V19: где сейчас участники прогулки по маршруту (для метки на карте маршрута).
CREATE TABLE route_live_locations (
    route_id   BIGINT NOT NULL REFERENCES routes(id) ON DELETE CASCADE,
    user_id    BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    latitude   DOUBLE PRECISION NOT NULL,
    longitude  DOUBLE PRECISION NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (route_id, user_id)
);
CREATE INDEX idx_route_live_locations_route_updated ON route_live_locations (route_id, updated_at);
