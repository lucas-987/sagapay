-- Every event of the outbox, oldest first, and the number of rows ever deleted from it: a deleted row is an event
-- that the comparison with Kafka would not see.
SELECT json_build_object(
    'deletedCount', (SELECT n_tup_del FROM pg_stat_user_tables WHERE relid = 'outbox'::regclass),
    'events', (SELECT coalesce(json_agg(json_build_object(
                          'id', id, 'type', event_type, 'aggregateId', aggregate_id, 'createdAt', created_at
                      ) ORDER BY created_at, id), '[]'::json)
               FROM outbox)
)::text;
