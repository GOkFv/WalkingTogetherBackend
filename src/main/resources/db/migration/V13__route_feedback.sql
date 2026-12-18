-- V13: отметки «пройдено» и оценки маршрутов.
CREATE TABLE route_completions (
    user_id      BIGINT      NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    route_id     BIGINT      NOT NULL REFERENCES routes(id) ON DELETE CASCADE,
    completed_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (user_id, route_id)
);

CREATE INDEX idx_route_completions_route ON route_completions (route_id);

CREATE TABLE route_ratings (
    user_id    BIGINT      NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    route_id   BIGINT      NOT NULL REFERENCES routes(id) ON DELETE CASCADE,
    rating     SMALLINT    NOT NULL CHECK (rating BETWEEN 1 AND 5),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (user_id, route_id)
);

CREATE INDEX idx_route_ratings_route ON route_ratings (route_id);
