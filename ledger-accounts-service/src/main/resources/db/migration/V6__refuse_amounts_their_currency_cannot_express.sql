-- An amount with more decimals than its currency allows cannot be read any more, and no migration rewrites
-- money: the upgrade stops instead. The decimals are those java.util.Currency gives each code.
DO $$
DECLARE
    found_count BIGINT;
    example TEXT;
BEGIN
    SELECT count(*), min(stored.description) INTO found_count, example
    FROM (
        SELECT format('account %s: %s %s', id, balance, currency) AS description, balance AS amount, currency
        FROM accounts
        UNION ALL
        SELECT format('reservation %s: %s %s', r.id, r.amount, a.currency), r.amount, a.currency
        FROM reservations r
        JOIN accounts a ON a.id = r.account_id
        UNION ALL
        SELECT format('posting %s: %s %s', p.id, p.amount, a.currency), p.amount, a.currency
        FROM postings p
        JOIN accounts a ON a.id = p.account_id
    ) AS stored
    WHERE scale(trim_scale(amount)) > CASE
        WHEN currency IN (
                'ADP', 'BEF', 'BIF', 'BYB', 'BYR', 'CLP', 'DJF', 'ESP', 'GNF', 'GRD', 'ISK', 'ITL', 'JPY', 'KMF', 'KRW',
                'LUF', 'MGF', 'PTE', 'PYG', 'ROL', 'RWF', 'TPE', 'TRL', 'UGX', 'UYI', 'VND', 'VUV', 'XAF', 'XOF', 'XPF')
            THEN 0
        WHEN currency IN ('BHD', 'IQD', 'JOD', 'KWD', 'LYD', 'OMR', 'TND') THEN 3
        WHEN currency IN (
                'CLF', 'XAG', 'XAU', 'XBA', 'XBB', 'XBC', 'XBD', 'XDR', 'XFO', 'XFU', 'XPD', 'XPT', 'XSU', 'XTS',
                'XUA', 'XXX')
            THEN 4
        ELSE 2
    END;
    IF found_count > 0 THEN
        RAISE EXCEPTION 'the ledger holds % amount(s) with more decimals than their currency allows, for example %. No migration rewrites money: correct these amounts, then upgrade again',
            found_count, example;
    END IF;
END $$;
