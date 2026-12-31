import { readFileSync, writeFileSync } from 'node:fs';

const LEDGER_DATABASE = 'ledger_svc';

// The query is a parameter of psql, not a shell word: its quotes reach the server as written.
export const SNAPSHOT_COMMAND = [
  'sh',
  '-c',
  `psql -U "$POSTGRES_USER" -d ${LEDGER_DATABASE} --no-psqlrc -At -c "$1"`,
  'sh',
  readFileSync(new URL('../../load/snapshot.sql', import.meta.url), 'utf8'),
];

export const takeSnapshot = ({ compose, file, now }) => {
  const snapshot = { takenAt: now().toISOString(), ...JSON.parse(compose.exec('postgres-ledger', SNAPSHOT_COMMAND)) };
  writeFileSync(file, `${JSON.stringify(snapshot, null, 2)}\n`);
  return snapshot;
};
