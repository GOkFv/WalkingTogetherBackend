-- V34: игра «Погоня за монстрами» полностью удалена из продукта.
-- V33__game.sql остаётся в истории Flyway (production уже применил V33),
-- поэтому игровые таблицы и все их данные удаляются отдельной миграцией.
-- Порядок: сначала game_bots (FK на game_sessions), затем game_sessions,
-- затем независимая статистика user_game_stats. Индексы и триггеры уходят
-- вместе с таблицами.
DROP TABLE IF EXISTS game_bots;
DROP TABLE IF EXISTS game_sessions;
DROP TABLE IF EXISTS user_game_stats;
