#!/bin/sh
# Creates what the connector of a service needs in the database of that service: the argument is `orchestrator` or
# `fraud`. The connection is given by the PG* variables of libpq, for a role that owns the outbox; its password and
# the connector's are mounted secrets. Running it again changes nothing but the password.
set -eu

case "${1:-}" in
    orchestrator) variable=ORCHESTRATOR_CONNECTOR_PASSWORD ;;
    fraud) variable=FRAUD_CONNECTOR_PASSWORD ;;
    *) echo "usage: create-outbox.sh orchestrator|fraud" >&2; exit 2 ;;
esac
password=$(cat "/run/secrets/$1_connector_password" 2>/dev/null) || password=
[ -n "$password" ] || { echo "set $variable in .env" >&2; exit 1; }
PGPASSWORD=$(cat "/run/secrets/$1_db_password")
export PGPASSWORD

# The password goes through the environment: an argument shows in the list of processes.
CONNECTOR_PASSWORD="$password" psql -v ON_ERROR_STOP=1 -v connector_role="$1_connector" -v outbox_name="$1_outbox" \
    -f "$(dirname "$0")/outbox.sql"
