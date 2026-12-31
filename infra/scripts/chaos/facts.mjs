import { readFileSync } from 'node:fs';
import { LIST_LIMIT } from './limits.mjs';
import { LEDGER_DATABASE, ORCHESTRATOR_DATABASE } from './names.mjs';

const readQuery = (name) => readFileSync(new URL(`../../load/chaos/${name}`, import.meta.url), 'utf8');

// The query goes through a pipe because psql substitutes variables in a script, not in a -c command.
const buildQueryCommand = ({ database, query, variables }) => [
  'sh',
  '-c',
  `printf "%s" "$1" | psql -U "$POSTGRES_USER" -d ${database} --no-psqlrc -At -v ON_ERROR_STOP=1 -f - ${variables.map((_, index) => `-v "$${index + 2}"`).join(' ')}`.trim(),
  'sh',
  query,
  ...variables,
];

const queryDatabase = ({ compose, target, file, variables }) =>
  compose.exec(target.service, buildQueryCommand({ database: target.database, query: readQuery(file), variables }));

const WHOLE_NUMBER = /^\d+$/;

// A count that is not a whole number is a failed query, not a number of transfers.
const queryCount = ({ target, file, runStart, compose }) => {
  const printed = queryDatabase({ compose, target, file, variables: [`run_start=${runStart}`] }).trim();
  if (!WHOLE_NUMBER.test(printed)) {
    throw new Error(`${file} printed ${JSON.stringify(printed)}, not a whole number`);
  }
  return Number.parseInt(printed, 10);
};

export const countCompletedTransfers = ({ compose, runStart }) =>
  queryCount({ compose, runStart, target: ORCHESTRATOR_DATABASE, file: 'completed-count.sql' });

export const countRunPostings = ({ compose, runStart }) =>
  queryCount({ compose, runStart, target: LEDGER_DATABASE, file: 'posting-count.sql' });

export const findUnsettledTransfers = ({ compose, runStart }) =>
  JSON.parse(queryDatabase({ compose, target: ORCHESTRATOR_DATABASE, file: 'unsettled.sql', variables: [`run_start=${runStart}`, `list_limit=${LIST_LIMIT}`] }));

export const findAffectedTransfers = ({ compose, runStart, readyAt }) =>
  JSON.parse(
    queryDatabase({
      compose,
      target: ORCHESTRATOR_DATABASE,
      file: 'affected.sql',
      variables: [`run_start=${runStart}`, `ready_at=${readyAt}`, `list_limit=${LIST_LIMIT}`],
    }),
  );

export const readOutboxEvents = ({ compose, target }) => JSON.parse(queryDatabase({ compose, target, file: 'outbox-events.sql', variables: [] }));
