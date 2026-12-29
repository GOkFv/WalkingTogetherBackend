-- V31: лимит участников 10000 для маршрутов и событий.
-- Меняем только DEFAULT: уже сохранённые значения маршрутов не трогаем.
ALTER TABLE routes
    ALTER COLUMN max_participants SET DEFAULT 10000;

-- У событий раньше не было вместимости: существующие события получают 10000.
ALTER TABLE events
    ADD COLUMN max_participants INTEGER NOT NULL DEFAULT 10000
        CONSTRAINT events_max_participants_check CHECK (max_participants BETWEEN 1 AND 10000);
