\getenv connector_password CONNECTOR_PASSWORD

-- The role reads the replication stream and nothing else: it holds no privilege on a table.
SELECT format('CREATE ROLE %I', :'connector_role')
WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = :'connector_role') \gexec
ALTER ROLE :"connector_role" LOGIN REPLICATION PASSWORD :'connector_password';

-- Only insertions are published: each row of the outbox is one event.
SELECT format('CREATE PUBLICATION %I FOR TABLE outbox WITH (publish = ''insert'')', :'outbox_name')
WHERE NOT EXISTS (SELECT FROM pg_publication WHERE pubname = :'outbox_name') \gexec

-- Created before the connector, which takes no snapshot: the slot keeps every event stored from now on.
SELECT pg_create_logical_replication_slot(:'outbox_name', 'pgoutput')
WHERE NOT EXISTS (SELECT FROM pg_replication_slots WHERE slot_name = :'outbox_name');
