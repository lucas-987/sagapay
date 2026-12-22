-- The number of postings (one per leg) written since :run_start.
SELECT count(*)::text FROM postings WHERE created_at > :'run_start';
