#!/bin/sh
# Creates the role the metrics exporter reads the database of a service with: the argument is `orchestrator` or
# `fraud`. The connection is given by the PG* variables of libpq, for a role that may create roles. Running it again
# changes nothing but the password.
set -eu

case "${1:-}" in
    orchestrator) variable=ORCHESTRATOR_OUTBOX_MONITOR_PASSWORD password="${ORCHESTRATOR_OUTBOX_MONITOR_PASSWORD:-}" ;;
    fraud) variable=FRAUD_OUTBOX_MONITOR_PASSWORD password="${FRAUD_OUTBOX_MONITOR_PASSWORD:-}" ;;
    *) echo "usage: create-outbox-monitor.sh orchestrator|fraud" >&2; exit 2 ;;
esac
[ -n "$password" ] || { echo "set $variable in .env" >&2; exit 1; }

# The password goes through the environment: an argument shows in the list of processes.
MONITOR_PASSWORD="$password" psql -v ON_ERROR_STOP=1 -v monitor_role="$1_outbox_monitor" \
    -f "$(dirname "$0")/outbox-monitor.sql"
