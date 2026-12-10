SELECT json_build_object(
    'publications', COALESCE((
        SELECT json_agg(json_build_object(
            'mangaExternalId', m.external_id, 'volume', c.volume, 'chapter', c.chapter_number,
            'publicationId', p.external_id, 'language', p.translated_language, 'firstSeenAt', p.first_seen_at))
        FROM manga m JOIN chapter c ON c.manga_id = m.id
        JOIN chapter_publication p ON p.chapter_id = c.id
        WHERE m.provider = 'mangadex' AND p.translated_language IN ('en','pt-br')
    ), '[]'::json),
    'checkpoints', COALESCE((
        SELECT json_agg(json_build_object('mangaExternalId', m.external_id, 'queryType', c.query_type,
            'confirmedThrough', c.confirmed_through))
        FROM sync_checkpoint c JOIN manga m ON m.id = c.manga_id
        WHERE m.provider = 'mangadex'
    ), '[]'::json)
);
