import { readFileSync } from 'node:fs';

const readQuery = (name) => readFileSync(new URL(`../../load/checks/${name}`, import.meta.url), 'utf8');

// The query goes through a pipe because psql substitutes variables in a script, not in a -c command.
export const buildFactsCommand = ({ database, query, runStart }) => [
  'sh',
  '-c',
  `printf "%s" "$1" | psql -U "$POSTGRES_USER" -d ${database} --no-psqlrc -At -v ON_ERROR_STOP=1 -v "run_start=$2" -f -`,
  'sh',
  query,
  runStart,
];

const DATABASES = {
  ledger: { service: 'postgres-ledger', database: 'ledger_svc', queryFile: 'ledger-facts.sql' },
  orchestrator: { service: 'postgres-orchestrator', database: 'orchestrator_svc', queryFile: 'orchestrator-facts.sql' },
};

export const readAccountingFacts = ({ compose, snapshot }) =>
  Object.fromEntries(
    Object.entries(DATABASES).map(([name, { service, database, queryFile }]) => [
      name,
      JSON.parse(compose.exec(service, buildFactsCommand({ database, query: readQuery(queryFile), runStart: snapshot.takenAt }))),
    ]),
  );
