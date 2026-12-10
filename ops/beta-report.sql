-- Run against the dedicated beta database. Use the latest complete UTC week.
WITH boundary AS (
    SELECT (date_trunc('week', CURRENT_TIMESTAMP AT TIME ZONE 'UTC')::date - 7) AS last_week
), readers AS (
    SELECT id FROM app_user WHERE role = 'USER' AND enabled
), preceding AS (
    SELECT a.user_id FROM beta_weekly_activity a JOIN readers r ON r.id = a.user_id
    CROSS JOIN boundary b WHERE a.week_start = b.last_week - 7
), latest AS (
    SELECT a.user_id FROM beta_weekly_activity a JOIN readers r ON r.id = a.user_id
    CROSS JOIN boundary b WHERE a.week_start = b.last_week
), activation AS (
    SELECT user_id FROM user_library JOIN readers ON id = user_id GROUP BY user_id HAVING count(*) >= 3
), counts AS (
    SELECT last_week,
           (SELECT count(*) FROM readers) AS enrolled,
           (SELECT count(*) FROM activation) AS following_three,
           (SELECT count(*) FROM preceding) AS active_previous_week,
           (SELECT count(*) FROM latest) AS active_last_week,
           (SELECT count(*) FROM preceding JOIN latest USING (user_id)) AS returned_last_week
    FROM boundary
)
SELECT *,
       round(100.0 * following_three / nullif(enrolled, 0), 1) AS activation_percent,
       round(100.0 * returned_last_week / nullif(active_previous_week, 0), 1) AS weekly_return_percent
FROM counts;
