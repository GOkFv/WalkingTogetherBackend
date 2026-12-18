-- V14: жалобы на сообщения чата через уже существующую таблицу content_reports.
ALTER TABLE content_reports
    DROP CONSTRAINT content_reports_target_type_check;

ALTER TABLE content_reports
    ADD CONSTRAINT content_reports_target_type_check
        CHECK (target_type IN ('ROUTE', 'USER', 'MESSAGE'));
