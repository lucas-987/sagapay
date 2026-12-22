SELECT json_build_object(
    'balances', (
        SELECT coalesce(json_object_agg(id, json_build_object('currency', currency, 'balance', balance::text)), '{}'::json)
        FROM accounts
    ),
    'balanceTotals', (
        SELECT coalesce(json_object_agg(currency, total), '{}'::json)
        FROM (SELECT currency, sum(balance)::text AS total FROM accounts GROUP BY currency) AS totals
    ),
    'postingTotals', (
        SELECT coalesce(json_object_agg(currency, json_build_object('debit', debit, 'credit', credit, 'count', count)), '{}'::json)
        FROM (
            SELECT a.currency,
                   coalesce(sum(p.amount) FILTER (WHERE p.leg = 'DEBIT'), 0)::text AS debit,
                   coalesce(sum(p.amount) FILTER (WHERE p.leg = 'CREDIT'), 0)::text AS credit,
                   count(p.id) AS count
            FROM postings p JOIN accounts a ON a.id = p.account_id
            GROUP BY a.currency
        ) AS totals
    )
)::text;
