CREATE ROLE ${fraudAppUsername} LOGIN PASSWORD '${fraudAppPassword}';
GRANT SELECT, INSERT, UPDATE ON fraud_cases, outbox TO ${fraudAppUsername};
GRANT SELECT, INSERT ON processed_events, outbox_quarantine TO ${fraudAppUsername};
