-- What the orchestrator database says of the transfers created since :run_start (the time of the opening snapshot).
SELECT json_build_object(
    'duplicates', (
        SELECT coalesce(json_agg(json_build_object(
                   'senderId', sender_id, 'idempotencyKey', idempotency_key, 'transferIds', transfer_ids)
                   ORDER BY sender_id, idempotency_key), '[]'::json)
        FROM (
            SELECT sender_id, idempotency_key, json_agg(id ORDER BY id) AS transfer_ids
            FROM transfers
            WHERE created_at > :'run_start'
            GROUP BY sender_id, idempotency_key
            HAVING count(*) > 1
        ) AS repeated
    ),
    'completedTransferIds', (
        SELECT coalesce(json_agg(id ORDER BY id), '[]'::json)
        FROM transfers
        WHERE created_at > :'run_start' AND status = 'POSTED'
    ),
    'completedByRecipient', (
        SELECT coalesce(json_object_agg(recipient_account_id, completed), '{}'::json)
        FROM (
            SELECT recipient_account_id, count(*) AS completed
            FROM transfers
            WHERE created_at > :'run_start' AND status = 'POSTED'
            GROUP BY recipient_account_id
        ) AS per_recipient
    ),
    'intermediate', (
        SELECT coalesce(json_agg(json_build_object('id', id, 'status', status) ORDER BY id), '[]'::json)
        FROM transfers
        WHERE created_at > :'run_start' AND status NOT IN ('POSTED', 'FAILED')
    ),
    'releasesDue', (
        SELECT coalesce(json_agg(json_build_object('id', t.id, 'status', t.status) ORDER BY t.id), '[]'::json)
        FROM transfers t
        WHERE t.created_at > :'run_start'
          AND (SELECT s.outcome FROM saga_steps s
               WHERE s.transfer_id = t.id AND s.step = 'RELEASE'
               ORDER BY s.id DESC LIMIT 1) = 'RETRY'
    )
)::text;
