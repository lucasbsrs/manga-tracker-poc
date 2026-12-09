CREATE INDEX user_library_recent_idx ON user_library (user_id, updated_at DESC, manga_id DESC);

CREATE FUNCTION refresh_library_tracking() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    work_id bigint := CASE WHEN TG_OP = 'INSERT' THEN NEW.manga_id ELSE OLD.manga_id END;
BEGIN
    PERFORM id FROM manga WHERE id = work_id FOR UPDATE;
    IF TG_OP = 'INSERT' THEN
        UPDATE manga SET tracking_enabled = true,
            next_sync_at = CASE WHEN tracking_cadence = 'ON_DEMAND' THEN NULL ELSE CURRENT_TIMESTAMP END
        WHERE id = work_id AND NOT tracking_enabled;
    ELSIF NOT EXISTS (SELECT 1 FROM user_library WHERE manga_id = work_id) THEN
        UPDATE manga SET tracking_enabled = false, next_sync_at = NULL WHERE id = work_id;
    END IF;
    RETURN NULL;
END;
$$;

CREATE TRIGGER user_library_tracking
AFTER INSERT OR DELETE ON user_library
FOR EACH ROW EXECUTE FUNCTION refresh_library_tracking();
