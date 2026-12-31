-- V35: явные границы сегментов записи трека для нового алгоритма Walk Together.
-- Новый клиент помечает первую точку каждого сегмента записи; старые точки
-- (и старые клиенты, не присылающие поле) получают FALSE и обрабатываются
-- по прежним правилам паузы/скачков.
ALTER TABLE walk_track_points
    ADD COLUMN starts_new_segment BOOLEAN NOT NULL DEFAULT FALSE;
