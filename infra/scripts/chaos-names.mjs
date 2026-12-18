// The names of the stack's services and databases, and of the file k6 leaves, that the modules of the
// chaos run share.
export const LEDGER_SERVICE = 'ledger-accounts-service';
export const SUMMARY_FILE = 'summary.json';
export const LEDGER_DATABASE = { service: 'postgres', database: 'ledger_svc' };
export const ORCHESTRATOR_DATABASE = { service: 'postgres-orchestrator', database: 'orchestrator_svc' };
