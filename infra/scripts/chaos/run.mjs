import { readFileSync } from 'node:fs';
import os from 'node:os';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { formatAccountingReport } from '../accounting/run.mjs';
import { describeFollowedTransfer, diagnoseOutage, followTransfer } from './diagnosis.mjs';
import { compareOutboxWithTopic, countEventsStoredDuringOutage, formatMissingEvents } from './events.mjs';
import { computePerformance, describeMachine } from './evidence.mjs';
import { parseChaosSettings, readLedgerScrapeIntervalSeconds } from './settings.mjs';
import { FRAUD_DATABASE, KAFKA_OUTAGE, LEDGER_OUTAGE, ORCHESTRATOR_DATABASE } from './names.mjs';
import { createChaosSteps } from './steps.mjs';
import { startCommand } from '../run/compose.mjs';
import { K6_IMAGE, getDefaultRunDirectory, getWorkloadCommand, prepareLoadStack, reportActiveSettings } from '../run/load-run.mjs';
import { MILLISECONDS_PER_SECOND } from './time-units.mjs';

// The configuration the stack's Prometheus runs with: the outage must last long enough for it to see.
const PROMETHEUS_CONFIGURATION = join(
  dirname(fileURLToPath(import.meta.url)),
  '../..',
  'observability/prometheus/prometheus.yml',
);

const POLL_INTERVAL_MS = 500;
// Grafana shows what happened a scrape, or a batch of spans and logs, after it happened.
const TELEMETRY_SETTLING_SECONDS = 60;
const TELEMETRY_POLL_INTERVAL_MS = 5000;
const PUBLICATION_POLL_INTERVAL_MS = 5000;

// Each outbox with the topic its connector publishes it to.
const OUTBOXES = [
  { name: 'orchestrator outbox', database: ORCHESTRATOR_DATABASE, topic: 'payments.transfers' },
  { name: 'fraud outbox', database: FRAUD_DATABASE, topic: 'payments.fraud.results' },
];

const toDeadline = (now, seconds) => now().getTime() + seconds * MILLISECONDS_PER_SECOND;

const describeTransfers = ({ count, transfers }) =>
  [transfers.map(({ id, status }) => `${id} (${status})`).join(', '), count > transfers.length ? ` and ${count - transfers.length} more` : '']
    .join('');

const formatChecks = (results) => results.map(({ name, violations }) => ({ name, passed: violations.length === 0, violations }));

const formatDiagnosisReport = (broken) =>
  broken
    .map(({ name, violations }) => [`FAIL ${name}: ${violations.length} violation(s)`, ...violations.map((violation) => `  ${violation}`)].join('\n'))
    .join('\n');

const getChaosSettings = ({ runDirectory, keep, ...settings }) => settings;

// The outage starts once enough transfers of the run have completed, wherever the workload is: a
// workload that is over by then leaves an outage that catches no transfer, and the run says so.
const runOutage = async ({ steps, settings, snapshot, now, wait, getWorkloadFailure, record }) => {
  const target = OUTAGE_TARGETS[settings.outage];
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
  await target.kill(steps);
  outage.downAt = now().toISOString();
  record('outage', outage);
  await wait(settings.outageSeconds * MILLISECONDS_PER_SECOND);
  outage.restartedAt = now().toISOString();
  try {
    await target.start(steps, { timeoutSeconds: settings.startupTimeoutSeconds });
  } catch (error) {
    throw new Error(`${target.name} did not become ready again within ${settings.startupTimeoutSeconds}s: ${error.message}`, { cause: error });
  }
  outage.readyAt = now().toISOString();
  record('outage', outage);
  return outage;
};

const startStack = async ({ steps, settings }) => {
  try {
    await steps.startStack({ timeoutSeconds: settings.startupTimeoutSeconds });
  } catch (error) {
    let unready = [];
    try {
      unready = await steps.findUnreadyServices();
    } catch {
      // The start failure stays the cause; a stack that cannot even be listed did not start.
    }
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
        `${unsettled.count} transfer(s) of the run still unsettled ${settings.recoveryTimeoutSeconds}s after ${OUTAGE_TARGETS[settings.outage].name} was back: ${describeTransfers(unsettled)}`,
      );
    }
    await wait(POLL_INTERVAL_MS);
  }
};

// An outbox that lost rows, or holds none, would pass a comparison that proves nothing.
const readComparableOutboxes = async (steps) => {
  const outboxes = [];
  for (const { name, database, topic } of OUTBOXES) {
    const { deletedCount, events } = await steps.readOutboxEvents(database);
    if (deletedCount > 0) {
      throw new Error(
        `the ${name} has had ${deletedCount} row(s) deleted since it was created: the events of these rows cannot be compared with Kafka`,
      );
    }
    if (events.length === 0) {
      throw new Error(`the ${name} holds no event: there is nothing to compare with ${topic}`);
    }
    outboxes.push({ name, topic, events });
  }
  return outboxes;
};

// A connector may still be publishing what the last transfers stored, so the topics are read again while an event
// is missing and the bound is not reached.
const provePublication = async ({ steps, outboxes, deadline, now, wait, record }) => {
  for (;;) {
    const comparisons = [];
    for (const { name, topic, events } of outboxes) {
      const publishedIds = await steps.readPublishedEventIds(topic);
      comparisons.push({ outbox: name, topic, ...compareOutboxWithTopic({ events, publishedIds }) });
    }
    const isComplete = comparisons.every(({ missing }) => missing.length === 0);
    if (isComplete || now().getTime() >= deadline) {
      record('events', comparisons);
      if (!isComplete) {
        throw new Error(formatMissingEvents(comparisons));
      }
      return;
    }
    await wait(PUBLICATION_POLL_INTERVAL_MS);
  }
};

// A lost event leaves its transfer unsettled: the events are compared even then, so that the failure names the
// missing one, and without waiting any longer.
const readSettledAndPublishedEvents = async ({ steps, settings, snapshot, now, wait, record }) => {
  let settlingFailure = null;
  try {
    await waitForSettling({ steps, settings, snapshot, now, wait });
  } catch (error) {
    settlingFailure = error;
  }
  const deadline = settlingFailure === null ? toDeadline(now, settings.recoveryTimeoutSeconds) : now().getTime();
  let outboxes;
  try {
    outboxes = await readComparableOutboxes(steps);
    await provePublication({ steps, outboxes, deadline, now, wait, record });
  } catch (error) {
    throw settlingFailure === null ? error : new Error(`${settlingFailure.message}\n${error.message}`, { cause: error });
  }
  if (settlingFailure !== null) {
    throw settlingFailure;
  }
  return outboxes.flatMap(({ events }) => events);
};

// The workload runs beside the outage and is bounded by its own setting; it is stopped as soon as the
// run fails, so that a failed run never waits for it.
const startWorkload = (steps, run, settings) => {
  const controller = new AbortController();
  let result = null;
  const ended = steps.startWorkload(run, { signal: controller.signal, timeoutSeconds: settings.workloadTimeoutSeconds }).then(
    (value) => {
      result = value;
    },
    (error) => {
      result = { error };
    },
  );
  const getFailure = () => {
    if (result === null) {
      return null;
    }
    return result.error ?? (result.status === 0 ? null : new Error(`the workload failed with exit status ${result.status}`));
  };
  return { ended, stop: () => controller.abort(), getFailure, getResult: () => result };
};

const recordFinalEvidence = async ({ steps, run, snapshot, now, outage, workload, findAffected, record }) => {
  const settledAt = now();
  record(
    'performance',
    computePerformance({
      summary: await steps.readSummary(run),
      workloadStartedAt: workload.getResult().startedAt,
      workloadEndedAt: workload.getResult().endedAt,
      settledAt,
      completedTransfers: await steps.countCompleted(snapshot),
      postings: await steps.countPostings(snapshot),
    }),
  );
  outage.affected = await findAffected();
  record('outage', outage);
};

const readDiagnosis = async ({ steps, snapshot, outage }) => {
  const telemetry = await steps.readOutageTelemetry(snapshot, outage);
  const followed = followTransfer(telemetry.transfers);
  const logs = followed === null ? null : await steps.readFollowedTransferLogs(snapshot, followed);
  return {
    transfer: describeFollowedTransfer(followed),
    checks: diagnoseOutage({ outage, telemetry, followed, logs }),
  };
};

// A check that does not hold is read again until the telemetry has had time to reach Grafana.
const proveDiagnosis = async ({ steps, snapshot, outage, now, wait, record }) => {
  const deadline = toDeadline(now, TELEMETRY_SETTLING_SECONDS);
  for (;;) {
    const { transfer, checks } = await readDiagnosis({ steps, snapshot, outage });
    const broken = checks.filter(({ violations }) => violations.length > 0);
    if (broken.length === 0 || now().getTime() >= deadline) {
      record('diagnosis', { transfer, checks: formatChecks(checks) });
      if (broken.length > 0) {
        throw new Error(`a diagnosis check does not hold\n${formatDiagnosisReport(broken)}`);
      }
      return;
    }
    await wait(TELEMETRY_POLL_INTERVAL_MS);
  }
};

// What a run can stop, with what differs from one outage to the other: how the failures name it, how the run is
// proven to have recovered, which gives how to count what the outage affected, and what Grafana has to show.
const OUTAGE_TARGETS = {
  [LEDGER_OUTAGE]: {
    name: 'the ledger',
    kill: (steps) => steps.killLedger(),
    start: (steps, options) => steps.startLedger(options),
    proveRecovered: async (context) => {
      await waitForSettling(context);
      return () => context.steps.findAffected(context.snapshot, { readyAt: context.outage.readyAt });
    },
    nothingAffected: 'the outage affected no transfer: no transfer created before the ledger was back called it afterwards',
    proveDiagnosis,
  },
  [KAFKA_OUTAGE]: {
    name: 'Kafka',
    kill: (steps) => steps.killKafka(),
    start: (steps, options) => steps.startKafka(options),
    proveRecovered: async (context) => {
      const events = await readSettledAndPublishedEvents(context);
      return () => ({ count: countEventsStoredDuringOutage({ events, outage: context.outage }) });
    },
    nothingAffected: 'the outage affected no event: none was stored while Kafka was down',
    // The diagnosis in Grafana follows a transfer the ledger refused: an outage of Kafka has none.
    proveDiagnosis: async () => {},
  },
};

const proveRecovery = async ({ steps, run, settings, now, wait, record }) => {
  await startStack({ steps, settings });
  await steps.reportSettings(run);
  const snapshot = await steps.snapshot(run);
  const workload = startWorkload(steps, run, settings);

  let outage;
  try {
    outage = await runOutage({ steps, settings, snapshot, now, wait, getWorkloadFailure: workload.getFailure, record });
  } catch (error) {
    workload.stop();
    throw error;
  } finally {
    await workload.ended;
  }
  const workloadFailure = workload.getFailure();
  if (workloadFailure !== null) {
    throw workloadFailure;
  }

  const target = OUTAGE_TARGETS[settings.outage];
  const findAffected = await target.proveRecovered({ steps, settings, snapshot, outage, now, wait, record });
  await recordFinalEvidence({ steps, run, snapshot, now, outage, workload, findAffected, record });
  if (outage.affected.count === 0) {
    throw new Error(target.nothingAffected);
  }
  const results = await steps.runChecks(snapshot);
  record('checks', formatChecks(results));
  const broken = results.filter(({ violations }) => violations.length > 0);
  if (broken.length > 0) {
    throw new Error(`an accounting check does not hold\n${formatAccountingReport(broken)}`);
  }
  await target.proveDiagnosis({ steps, snapshot, outage, now, wait, record });
};

// Every step is bounded by a setting; a failure names its cause and leaves the error to the caller. The
// stack is removed unless asked to keep it, and a failed removal never hides the failure that came first.
// The result is recorded last, with the evidence of the steps that ran, so that it says what the command
// returns: a removal that fails after a pass makes the run fail.
export const runChaos = async ({ steps, settings, now, wait, warn }) => {
  const run = await steps.prepare();
  const record = (name, data) => steps.recordEvidence(run, name, data);
  let failure = null;
  try {
    record('chaos-settings', getChaosSettings(settings));
    record('machine', steps.describeMachine());
    await proveRecovery({ steps, run, settings, now, wait, record });
  } catch (error) {
    failure = error;
  }
  if (!settings.keep) {
    try {
      await steps.removeStack(run);
    } catch (stopError) {
      if (failure === null) {
        failure = stopError;
      } else {
        warn(`the stack could not be removed: ${stopError.message}`);
      }
    }
  }
  try {
    record('result', failure === null ? { passed: true, reason: null } : { passed: false, reason: failure.message });
  } catch (recordError) {
    if (failure === null) {
      throw recordError;
    }
    warn(`the result could not be recorded: ${recordError.message}`);
  }
  if (failure !== null) {
    throw failure;
  }
  return 0;
};

export const reportChaosRun = async ({ execute, runDirectory, writeStdout, writeStderr }) => {
  try {
    const exitCode = await execute();
    writeStdout(`the run passed; its evidence is in ${runDirectory}\n`);
    return exitCode;
  } catch (error) {
    writeStderr(`the run failed: ${error.message}\nits evidence is in ${runDirectory}\n`);
    return 1;
  }
};

const main = async () => {
  const settings = parseChaosSettings(
    process.argv.slice(2),
    readLedgerScrapeIntervalSeconds(readFileSync(PROMETHEUS_CONFIGURATION, 'utf8')),
  );
  const runDirectory = resolve(settings.runDirectory ?? getDefaultRunDirectory());
  const steps = createChaosSteps({
    prepareStack: () => prepareLoadStack({ profileName: settings.profile, seed: settings.seed, runDirectory, observability: true }),
    getWorkloadCommand,
    startCommand,
    reportSettings: reportActiveSettings,
    describeMachine: () => describeMachine({ os, nodeVersion: process.version, k6Image: K6_IMAGE }),
    now: () => new Date(),
  });
  const writeStderr = (text) => process.stderr.write(text);
  process.exitCode = await reportChaosRun({
    execute: () =>
      runChaos({
        steps,
        settings,
        now: () => new Date(),
        wait: (milliseconds) => new Promise((resolveWait) => setTimeout(resolveWait, milliseconds)),
        warn: (message) => writeStderr(`${message}\n`),
      }),
    runDirectory,
    writeStdout: (text) => process.stdout.write(text),
    writeStderr,
  });
};

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  main().catch((error) => {
    process.stderr.write(`${error.message}\n`);
    process.exitCode = 1;
  });
}
