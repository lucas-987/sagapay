-- The transfers an outage that ended at :ready_at caught: created since :run_start and before the ledger
-- was back, and still calling it (reserve, post or release) once it was. The count is whole, the list is cut.
WITH affected AS (
    SELECT t.id, t.status
    FROM transfers t
    WHERE t.created_at > :'run_start'
      AND t.created_at < :'ready_at'
      AND EXISTS (SELECT 1 FROM saga_steps s
                  WHERE s.transfer_id = t.id AND s.step IN ('RESERVE', 'POST', 'RELEASE') AND s.at >= :'ready_at')
)
SELECT json_build_object(
    'count', (SELECT count(*) FROM affected),
    'transfers', (SELECT coalesce(json_agg(json_build_object('id', id, 'status', status) ORDER BY id), '[]'::json)
                  FROM (SELECT id, status FROM affected ORDER BY id LIMIT :list_limit) AS listed)
)::text;
