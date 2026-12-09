ALTER TABLE manga
    ADD COLUMN tracking_enabled boolean NOT NULL DEFAULT true,
    ADD COLUMN tracking_cadence text NOT NULL DEFAULT 'ACTIVE'
        CHECK (tracking_cadence IN ('ACTIVE', 'MONTHLY', 'HIATUS', 'ON_DEMAND')),
    ADD COLUMN next_sync_at timestamptz;

UPDATE manga
SET tracking_cadence = CASE lower(status)
    WHEN 'completed' THEN 'ON_DEMAND'
    WHEN 'cancelled' THEN 'ON_DEMAND'
    WHEN 'hiatus' THEN 'HIATUS'
    ELSE 'ACTIVE'
END;

CREATE INDEX manga_due_tracking_idx ON manga ((COALESCE(next_sync_at, tracking_started_at)), id)
    WHERE tracking_enabled AND tracking_cadence <> 'ON_DEMAND';

CREATE INDEX sync_run_open_requested_idx ON sync_run (requested_at, manga_id)
    WHERE status IN ('PENDING', 'RUNNING') AND sync_type = 'INCREMENTAL';
