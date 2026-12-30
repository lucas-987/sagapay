-- pg_monitor reads the statistics views the exporter collects from, and no table of the service.
SELECT 'CREATE ROLE database_monitor'
WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'database_monitor') \gexec
ALTER ROLE database_monitor LOGIN PASSWORD :'monitor_password';
GRANT pg_monitor TO database_monitor;
