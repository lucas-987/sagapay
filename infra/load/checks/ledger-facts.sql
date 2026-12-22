-- The closing state of the ledger database and what the run posted since :run_start (the time of the opening snapshot).
SELECT json_build_object(
    'balances', (
        SELECT coalesce(json_object_agg(id, json_build_object('currency', currency, 'balance', balance::text)), '{}'::json)
        FROM accounts
    ),
    'runPostings', (
        SELECT coalesce(json_object_agg(account_id, json_build_object(
                   'currency', currency, 'debit', debit, 'credit', credit, 'creditCount', credit_count)), '{}'::json)
        FROM (
            SELECT p.account_id, a.currency,
                   coalesce(sum(p.amount) FILTER (WHERE p.leg = 'DEBIT'), 0)::text AS debit,
                   coalesce(sum(p.amount) FILTER (WHERE p.leg = 'CREDIT'), 0)::text AS credit,
                   count(*) FILTER (WHERE p.leg = 'CREDIT') AS credit_count
            FROM postings p JOIN accounts a ON a.id = p.account_id
            WHERE p.created_at > :'run_start'
            GROUP BY p.account_id, a.currency
        ) AS per_account
    ),
    'runEffects', (
        SELECT coalesce(json_object_agg(transfer_id, effects), '{}'::json)
        FROM (
            SELECT transfer_id, count(DISTINCT entry_group) AS effects
            FROM postings
            WHERE created_at > :'run_start'
            GROUP BY transfer_id
        ) AS per_transfer
    ),
    'activeReservations', (
        SELECT coalesce(json_agg(json_build_object(
                   'id', id, 'transferId', transfer_id, 'accountId', account_id, 'amount', amount::text) ORDER BY id), '[]'::json)
        FROM reservations
        WHERE status = 'ACTIVE' AND created_at > :'run_start'
    )
)::text;
