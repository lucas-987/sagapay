-- The transfers created since :run_start that are not settled: neither completed nor failed, or failed
-- with a release still due (the latest RELEASE step is a retry). The count is whole, the list is cut.
WITH unsettled AS (
    SELECT t.id, t.status
    FROM transfers t
    WHERE t.created_at > :'run_start'
      AND (t.status NOT IN ('POSTED', 'FAILED')
           OR (SELECT s.outcome FROM saga_steps s
               WHERE s.transfer_id = t.id AND s.step = 'RELEASE'
               ORDER BY s.id DESC LIMIT 1) = 'RETRY')
)
SELECT json_build_object(
    'count', (SELECT count(*) FROM unsettled),
    'transfers', (SELECT coalesce(json_agg(json_build_object('id', id, 'status', status) ORDER BY id), '[]'::json)
                  FROM (SELECT id, status FROM unsettled ORDER BY id LIMIT :list_limit) AS listed)
)::text;
