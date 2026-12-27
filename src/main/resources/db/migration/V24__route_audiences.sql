-- V24: аудитории видимости маршрута.
ALTER TABLE routes DROP CONSTRAINT routes_visibility_check;
ALTER TABLE routes ADD CONSTRAINT routes_visibility_check
    CHECK (visibility IN ('PUBLIC', 'UNLISTED', 'FRIENDS', 'FOLLOWERS', 'CLOSE', 'ONLY_ME'));
