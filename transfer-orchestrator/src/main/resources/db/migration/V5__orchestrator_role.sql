CREATE ROLE ${orchestratorAppUsername} LOGIN PASSWORD '${orchestratorAppPassword}';
GRANT SELECT, INSERT, UPDATE ON transfers, outbox TO ${orchestratorAppUsername};
-- The identity column of saga_steps needs no privilege on its sequence.
GRANT SELECT, INSERT ON saga_steps, processed_events, outbox_quarantine TO ${orchestratorAppUsername};
