\getenv monitor_password MONITOR_PASSWORD

-- pg_monitor reads the statistics views the exporter collects from, and no table of the service.
SELECT format('CREATE ROLE %I', :'monitor_role')
WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = :'monitor_role') \gexec
ALTER ROLE :"monitor_role" LOGIN PASSWORD :'monitor_password';
GRANT pg_monitor TO :"monitor_role";
