import { formatAccountingReport } from './accounting-run.mjs';
import { computePerformance } from './chaos-evidence.mjs';

const POLL_INTERVAL_MS = 500;
const MILLISECONDS_PER_SECOND = 1000;

const toDeadline = (now, seconds) => now().getTime() + seconds * MILLISECONDS_PER_SECOND;

const describeTransfers = ({ count, transfers }) =>
  [transfers.map(({ id, status }) => `${id} (${status})`).join(', '), count > transfers.length ? ` and ${count - transfers.length} more` : '']
    .join('');

const formatChecks = (results) => results.map(({ name, violations }) => ({ name, passed: violations.length === 0, violations }));

const getChaosSettings = ({ runDirectory, keep, ...settings }) => settings;

// The outage starts once enough transfers of the run have completed, wherever the workload is: a
// workload that is over by then leaves an outage that catches no transfer, and the run says so.
const runOutage = async ({ steps, settings, snapshot, now, wait, getWorkloadFailure, record }) => {
  const deadline = toDeadline(now, settings.observeTimeoutSeconds);
  for (;;) {
    const failure = getWorkloadFailure();
    if (failure !== null) {
      throw failure;
    }
    const completed = await steps.countCompleted(snapshot);
    if (completed >= settings.outageAfterCompleted) {
      break;
    }
    if (now().getTime() >= deadline) {
      throw new Error(
        `no outage started: ${completed} of ${settings.outageAfterCompleted} transfers completed within ${settings.observeTimeoutSeconds}s`,
      );
    }
    await wait(POLL_INTERVAL_MS);
  }
  const outage = { killedAt: now().toISOString(), outageSeconds: settings.outageSeconds };
  await steps.killLedger();
  record('outage', outage);
  await wait(settings.outageSeconds * MILLISECONDS_PER_SECOND);
  outage.restartedAt = now().toISOString();
  try {
    await steps.startLedger({ timeoutSeconds: settings.startupTimeoutSeconds });
  } catch (error) {
    throw new Error(`the ledger did not become ready again within ${settings.startupTimeoutSeconds}s: ${error.message}`, { cause: error });
  }
  outage.readyAt = now().toISOString();
  record('outage', outage);
  return outage;
};

const startStack = async ({ steps, run, settings }) => {
  try {
    await steps.start(run, { timeoutSeconds: settings.startupTimeoutSeconds });
  } catch (error) {
    const unready = await steps.findUnreadyServices();
    throw new Error(
      unready.length === 0
        ? `the stack did not start: ${error.message}`
        : `the stack did not become ready within ${settings.startupTimeoutSeconds}s: ${unready.join(', ')} not ready`,
      { cause: error },
    );
  }
};

const waitForSettling = async ({ steps, settings, snapshot, now, wait }) => {
  const deadline = toDeadline(now, settings.recoveryTimeoutSeconds);
  for (;;) {
    const unsettled = await steps.findUnsettled(snapshot);
    if (unsettled.count === 0) {
      return;
    }
    if (now().getTime() >= deadline) {
      throw new Error(
        `${unsettled.count} transfer(s) of the run still unsettled ${settings.recoveryTimeoutSeconds}s after the ledger was back: ${describeTransfers(unsettled)}`,
      );
    }
    await wait(POLL_INTERVAL_MS);
  }
};

const proveRecovery = async ({ steps, run, settings, now, wait, record }) => {
  await startStack({ steps, run, settings });
  await steps.report(run);
  const snapshot = await steps.snapshot(run);
  let workloadResult = null;
  const workload = steps.startWorkload(run).then(
    (result) => {
      workloadResult = result;
      return result;
    },
    (error) => {
      workloadResult = { error };
      return workloadResult;
    },
  );
  const getWorkloadFailure = () => {
    if (workloadResult === null) {
      return null;
    }
    return workloadResult.error ?? (workloadResult.status === 0 ? null : new Error(`the workload failed with exit status ${workloadResult.status}`));
  };

  let outage;
  try {
    outage = await runOutage({ steps, settings, snapshot, now, wait, getWorkloadFailure, record });
  } finally {
    await workload;
  }
  const workloadFailure = getWorkloadFailure();
  if (workloadFailure !== null) {
    throw workloadFailure;
  }

  await waitForSettling({ steps, settings, snapshot, now, wait });
  const settledAt = now();
  record(
    'performance',
    computePerformance({
      summary: await steps.readSummary(run),
      workloadStartedAt: workloadResult.startedAt,
      workloadEndedAt: workloadResult.endedAt,
      settledAt,
      completedTransfers: await steps.countCompleted(snapshot),
      postings: await steps.countPostings(snapshot),
    }),
  );
  outage.affected = await steps.findAffected(snapshot, { readyAt: outage.readyAt });
  record('outage', outage);
  if (outage.affected.count === 0) {
    throw new Error('the outage affected no transfer: no transfer created before the ledger was back called it afterwards');
  }
  const results = await steps.runChecks(snapshot);
  record('checks', formatChecks(results));
  const broken = results.filter(({ violations }) => violations.length > 0);
  if (broken.length > 0) {
    throw new Error(`an accounting check does not hold\n${formatAccountingReport(broken)}`);
  }
};

// Every step is bounded by a setting; a failure names its cause, is recorded with the evidence of the
// steps that ran, and leaves the error to the caller. The stack is removed unless asked to keep it, and a
// failed removal never hides the failure that came first.
export const runChaos = async ({ steps, settings, now, wait, warn }) => {
  const run = await steps.prepare();
  const record = (name, data) => steps.record(run, name, data);
  let failure = null;
  try {
    record('chaos-settings', getChaosSettings(settings));
    record('machine', steps.describeMachine());
    await proveRecovery({ steps, run, settings, now, wait, record });
    record('result', { passed: true, reason: null });
    return 0;
  } catch (error) {
    failure = error;
    record('result', { passed: false, reason: error.message });
    throw error;
  } finally {
    if (!settings.keep) {
      try {
        await steps.stop(run);
      } catch (stopError) {
        if (failure === null) {
          throw stopError;
        }
        warn(`the stack could not be removed: ${stopError.message}`);
      }
    }
  }
};
