-- The number of transfers created since :run_start that are completed.
SELECT count(*)::text FROM transfers WHERE created_at > :'run_start' AND status = 'POSTED';
