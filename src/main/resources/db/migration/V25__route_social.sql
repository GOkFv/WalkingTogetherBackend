-- V25: лайки, комментарии и «Сложные моменты» маршрутов.
CREATE TABLE route_likes (
    route_id   BIGINT NOT NULL REFERENCES routes(id) ON DELETE CASCADE,
    user_id    BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (route_id, user_id)
);
CREATE INDEX idx_route_likes_route ON route_likes (route_id);

CREATE TABLE route_comments (
    id         BIGSERIAL PRIMARY KEY,
    route_id   BIGINT NOT NULL REFERENCES routes(id) ON DELETE CASCADE,
    user_id    BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    body       VARCHAR(1000) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted_at TIMESTAMPTZ
);
CREATE INDEX idx_route_comments_route ON route_comments (route_id, created_at);

CREATE TABLE route_difficulties (
    id         BIGSERIAL PRIMARY KEY,
    route_id   BIGINT NOT NULL REFERENCES routes(id) ON DELETE CASCADE,
    user_id    BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    kind       VARCHAR(24) NOT NULL,
    comment    VARCHAR(500),
    latitude   DOUBLE PRECISION,
    longitude  DOUBLE PRECISION,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_route_difficulties_route ON route_difficulties (route_id, created_at);
