#!/bin/sh
# Creates the role the metrics exporter reads a database with. The connection is given by the PG* variables of libpq,
# for a role that may create roles. Running it again changes nothing but the password.
set -eu

[ -n "${DATABASE_MONITOR_PASSWORD:-}" ] || { echo "set DATABASE_MONITOR_PASSWORD in .env" >&2; exit 1; }

psql -v ON_ERROR_STOP=1 -v monitor_password="$DATABASE_MONITOR_PASSWORD" -f "$(dirname "$0")/database-monitor.sql"
