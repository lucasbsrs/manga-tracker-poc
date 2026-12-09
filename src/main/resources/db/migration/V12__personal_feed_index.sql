CREATE INDEX chapter_publication_feed_idx
    ON chapter_publication (chapter_id, translated_language, publish_at, id)
    WHERE detection_delay_seconds IS NOT NULL AND publish_at IS NOT NULL;
