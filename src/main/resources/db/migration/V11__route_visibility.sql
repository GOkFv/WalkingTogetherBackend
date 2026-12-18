-- V11: приватность маршрута. PUBLIC — обычный маршрут в ленте;
-- UNLISTED — скрыт из общей ленты и доступен только владельцу и участникам
-- (приглашённый становится участником через invite-код).
ALTER TABLE routes
    ADD COLUMN visibility VARCHAR(16) NOT NULL DEFAULT 'PUBLIC';

ALTER TABLE routes
    ADD CONSTRAINT routes_visibility_check
        CHECK (visibility IN ('PUBLIC', 'UNLISTED'));
