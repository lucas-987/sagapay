// The outages a run can cause, as `--outage` takes them.
export const LEDGER_OUTAGE = 'ledger';
export const KAFKA_OUTAGE = 'kafka';

// The names of the stack's services and databases, of the file k6 leaves and of the span the resumption job
// opens, that the modules of the chaos run share. The span is named in the orchestrator, which these
// scripts cannot import.
export const LEDGER_SERVICE = 'ledger-accounts-service';
export const KAFKA_SERVICE = 'kafka';
export const SUMMARY_FILE = 'summary.json';
export const LEDGER_DATABASE = { service: 'postgres-ledger', database: 'ledger_svc' };
export const ORCHESTRATOR_DATABASE = { service: 'postgres-orchestrator', database: 'orchestrator_svc' };
export const FRAUD_DATABASE = { service: 'postgres-fraud', database: 'fraud_svc' };
export const GATEWAY_SERVICE = 'api-gateway';
export const ORCHESTRATOR_SERVICE = 'transfer-orchestrator';
export const FRAUD_SERVICE = 'fraud-detection-service';
export const TRANSFER_RESUMPTION_SPAN = 'transfer-resumption';
