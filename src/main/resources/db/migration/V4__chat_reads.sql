-- V4: read-статусы чата. Одна строка на пару (пользователь, маршрут) хранит
-- максимальный id сообщения, которое пользователь уже прочитал. Непрочитанные
-- считаются как сообщения маршрута с id > last_read_id, кроме своих и удалённых.
--
-- PK (user_id, route_id) делает upsert идемпотентным; FK с ON DELETE CASCADE
-- удаляет отметки вместе с пользователем или маршрутом.

CREATE TABLE IF NOT EXISTS chat_reads (
    user_id      BIGINT      NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    route_id     BIGINT      NOT NULL REFERENCES routes (id) ON DELETE CASCADE,
    last_read_id BIGINT      NOT NULL DEFAULT 0,
    updated_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (user_id, route_id)
);

-- Удаление маршрута и выборки по маршруту используют PK по user_id, поэтому
-- отдельный индекс по route_id нужен для FK/CASCADE и служебных запросов.
CREATE INDEX IF NOT EXISTS chat_reads_route_idx ON chat_reads (route_id);
