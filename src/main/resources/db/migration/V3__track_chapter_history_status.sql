ALTER TABLE sync_checkpoint
    ADD COLUMN history_status text CHECK (history_status IN ('RUNNING', 'COMPLETED', 'PARTIAL', 'FAILED'));

CREATE INDEX chapter_manga_id_idx ON chapter (manga_id, id);
