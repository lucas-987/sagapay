CREATE ROLE ${ledgerAppUsername} LOGIN PASSWORD '${ledgerAppPassword}';
GRANT SELECT, INSERT, UPDATE ON accounts, reservations TO ${ledgerAppUsername};
GRANT SELECT, INSERT ON postings, transfer_idempotency TO ${ledgerAppUsername};
