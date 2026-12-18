import { readFileSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { runAccountingChecks } from './accounting-run.mjs';
import { countCompletedTransfers, countRunPostings, findAffectedTransfers, findUnsettledTransfers } from './chaos-facts.mjs';
import { LEDGER_SERVICE, SUMMARY_FILE } from './chaos-names.mjs';
import { takeSnapshot } from './snapshot.mjs';

const MILLISECONDS_PER_SECOND = 1000;

const formatWorkloadFailure = ({ command, args }, result) =>
  `k6 did not finish: ${command} ${args.join(' ')}; stderr: ${result.stderr}`;

// The steps of a chaos run on a real stack. The Compose project exists once the stack is prepared, so
// every step that needs it reads it from there.
export const createChaosSteps = ({ prepareStack, getWorkloadCommand, startCommand, reportSettings, describeMachine, now }) => {
  let compose;
  return {
    prepare: async () => {
      const prepared = await prepareStack();
      compose = prepared.compose;
      return prepared.run;
    },
    recordEvidence: (run, name, data) => {
      writeFileSync(join(run.runDirectory, `${name}.json`), `${JSON.stringify(data, null, 2)}\n`);
    },
    describeMachine,
    startStack: ({ timeoutSeconds }) => compose.up({ timeoutSeconds }),
    findUnreadyServices: () => compose.listUnreadyServices(),
    reportSettings: (run) => reportSettings({ settings: run.settings, compose }),
    snapshot: (run) => takeSnapshot({ compose, file: run.files.snapshot, now }),
    startWorkload: async (run, { signal, timeoutSeconds }) => {
      const workloadCommand = getWorkloadCommand(run.runDirectory);
      const startedAt = now();
      const result = await startCommand(workloadCommand.command, workloadCommand.args, {}, {
        timeoutMs: timeoutSeconds * MILLISECONDS_PER_SECOND,
        signal,
      });
      if (result.timedOut) {
        throw new Error(`the workload did not end within ${timeoutSeconds}s`);
      }
      if (result.status === null) {
        throw new Error(formatWorkloadFailure(workloadCommand, result));
      }
      return { status: result.status, startedAt, endedAt: now() };
    },
    readSummary: (run) => {
      const file = join(run.runDirectory, SUMMARY_FILE);
      try {
        return JSON.parse(readFileSync(file, 'utf8'));
      } catch (error) {
        throw new Error(`cannot read ${file}: ${error.code}`, { cause: error });
      }
    },
    countCompleted: (snapshot) => countCompletedTransfers({ compose, runStart: snapshot.takenAt }),
    countPostings: (snapshot) => countRunPostings({ compose, runStart: snapshot.takenAt }),
    findUnsettled: (snapshot) => findUnsettledTransfers({ compose, runStart: snapshot.takenAt }),
    findAffected: (snapshot, { readyAt }) => findAffectedTransfers({ compose, runStart: snapshot.takenAt, readyAt }),
    killLedger: () => compose.kill(LEDGER_SERVICE),
    startLedger: ({ timeoutSeconds }) => compose.startService(LEDGER_SERVICE, { timeoutSeconds }),
    runChecks: (snapshot) => runAccountingChecks({ compose, snapshot }),
    removeStack: () => compose.down(),
  };
};
