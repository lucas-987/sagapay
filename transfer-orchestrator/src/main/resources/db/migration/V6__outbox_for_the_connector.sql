-- An amount with more decimals than its currency allows cannot be read any more, and no migration rewrites
-- money: the upgrade stops instead. The decimals are those java.util.Currency gives each code.
DO $$
DECLARE
    found_count BIGINT;
    example TEXT;
BEGIN
    SELECT count(*), min(format('transfer %s: %s %s', id, amount, currency)) INTO found_count, example
    FROM transfers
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
        RAISE EXCEPTION 'transfers holds % amount(s) with more decimals than their currency allows, for example %. No migration rewrites money: correct these amounts, then upgrade again',
            found_count, example;
    END IF;
END $$;

-- Prepares the outbox for Debezium, which publishes it from the database log and writes nothing back.

-- No row may be written between the check below and the changes that follow it.
LOCK TABLE outbox IN ACCESS EXCLUSIVE MODE;

-- Only the relay being replaced publishes the rows already stored: what it has not sent would be lost.
DO $$
BEGIN
    IF EXISTS (SELECT FROM outbox WHERE published_at IS NULL) OR EXISTS (SELECT FROM outbox_quarantine) THEN
        RAISE EXCEPTION 'the outbox holds events that are not published: let the relay publish them first';
    END IF;
END $$;

DROP TABLE outbox_quarantine;
-- Every row left is published, and holds its event in a format no consumer reads any more.
TRUNCATE TABLE outbox;

-- The payload is the value published to Kafka, the record in the message format of the schema registry.
ALTER TABLE outbox ALTER COLUMN payload TYPE BYTEA USING convert_to(payload::text, 'UTF8');
ALTER TABLE outbox DROP COLUMN published_at;

-- The purge job of the service deletes old rows, and finds them by their age. It also locks the rows it
-- picks, which needs the UPDATE privilege the role already holds on the table.
GRANT DELETE ON outbox TO ${orchestratorAppUsername};
CREATE INDEX idx_outbox_created_at ON outbox(created_at);
