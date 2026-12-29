-- V32: друг-уведомления в серверном inbox (fallback, когда push недоступен).
-- Расширяем CHECK типов, не меняя остальную схему server_notifications.
ALTER TABLE server_notifications
    DROP CONSTRAINT IF EXISTS server_notifications_type_check;

ALTER TABLE server_notifications
    ADD CONSTRAINT server_notifications_type_check CHECK (type IN (
        'DIRECT_MESSAGE', 'ROUTE_UPDATED', 'ROUTE_CANCELLED', 'ROUTE_INVITE',
        'USER_JOINED', 'USER_LEFT', 'FRIEND_REQUEST', 'FRIEND_ACCEPTED'
    ));
