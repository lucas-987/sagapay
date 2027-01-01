import { parseArgs } from 'node:util';
import { KAFKA_OUTAGE, LEDGER_OUTAGE } from './names.mjs';

// The `up` series of the ledger shows 0 only if a scrape falls inside the outage: two intervals of
// Prometheus's scraping, with a margin for a scrape that is late.
const SCRAPES_INSIDE_THE_OUTAGE = 2;
const LATE_SCRAPE_MARGIN_SECONDS = 10;
const LEDGER_SCRAPE_JOB = 'ledger-accounts-service';

const DURATION_UNIT_SECONDS = { ms: 0.001, s: 1, m: 60, h: 3600 };
const DURATION_PART = /(\d+)(ms|s|m|h)/g;
const SCRAPE_INTERVAL_LINE = /^\s*scrape_interval:\s*(\S+)\s*$/;
const JOB_NAME_LINE = /^\s*-\s*job_name:\s*(\S+)\s*$/;

/** A Prometheus duration such as `15s` or `1m30s`, in seconds. */
const parseDurationSeconds = (text) => {
  const parts = [...text.matchAll(DURATION_PART)];
  if (parts.length === 0 || parts.map((part) => part[0]).join('') !== text) {
    throw new RangeError(`scrape_interval ${JSON.stringify(text)} is not a Prometheus duration`);
  }
  return parts.reduce((seconds, [, amount, unit]) => seconds + Number(amount) * DURATION_UNIT_SECONDS[unit], 0);
};

/**
 * How often Prometheus scrapes the ledger, read from the configuration the stack mounts: the
 * ledger job's own interval, else the global one. Only the two keys are read, line by line, so the
 * file needs no YAML library.
 */
export const readLedgerScrapeIntervalSeconds = (prometheusConfiguration) => {
  let globalInterval;
  let ledgerInterval;
  let section;
  let job;
  for (const line of prometheusConfiguration.split('\n')) {
    if (/^\S/.test(line)) {
      section = line.trim();
      job = undefined;
      continue;
    }
    const jobName = line.match(JOB_NAME_LINE);
    if (jobName) {
      job = jobName[1];
      continue;
    }
    const interval = line.match(SCRAPE_INTERVAL_LINE);
    if (interval && section === 'global:') {
      globalInterval = interval[1];
    } else if (interval && section === 'scrape_configs:' && job === LEDGER_SCRAPE_JOB) {
      ledgerInterval = interval[1];
    }
  }
  const interval = ledgerInterval ?? globalInterval;
  if (interval === undefined) {
    throw new RangeError('the Prometheus configuration sets no scrape_interval for the ledger');
  }
  return parseDurationSeconds(interval);
};

export const computeMinimumOutageSeconds = (scrapeIntervalSeconds) =>
  Math.ceil(SCRAPES_INSIDE_THE_OUTAGE * scrapeIntervalSeconds + LATE_SCRAPE_MARGIN_SECONDS);

const DEFAULTS = {
  startupTimeoutSeconds: 600,
  recoveryTimeoutSeconds: 300,
  observeTimeoutSeconds: 120,
  outageAfterCompleted: 10,
  workloadTimeoutSeconds: 900,
};

const OUTAGE_NAMES = [LEDGER_OUTAGE, KAFKA_OUTAGE];

const WHOLE_NUMBER = /^\d+$/;

const parseWholeNumber = (option, text, minimum) => {
  if (!WHOLE_NUMBER.test(text) || Number.parseInt(text, 10) < minimum) {
    throw new RangeError(
      `--${option} must be a ${minimum === 0 ? 'whole number' : 'positive whole number'}, got ${JSON.stringify(text)}`,
    );
  }
  return Number.parseInt(text, 10);
};

const parseOutageTarget = (text) => {
  if (!OUTAGE_NAMES.includes(text)) {
    throw new RangeError(`--outage must be ${OUTAGE_NAMES.join(' or ')}, got ${JSON.stringify(text)}`);
  }
  return text;
};

// The minimum only holds for the ledger, whose outage has to show in Prometheus.
const parseOutageSeconds = (text, outage, scrapeIntervalSeconds) => {
  const seconds = parseWholeNumber('outage-seconds', text, 1);
  const minimum = computeMinimumOutageSeconds(scrapeIntervalSeconds);
  if (outage === LEDGER_OUTAGE && seconds < minimum) {
    throw new RangeError(
      `--outage-seconds must be at least ${minimum}, got ${seconds}: Prometheus scrapes the ledger every ${scrapeIntervalSeconds} seconds, and a shorter outage may leave the ledger no failed scrape, so no gap in its up series`,
    );
  }
  return seconds;
};

/** The default outage is the shortest one Prometheus is sure to see at that scrape interval. */
export const parseChaosSettings = (argv, scrapeIntervalSeconds) => {
  const { values } = parseArgs({
    args: argv,
    options: {
      profile: { type: 'string', default: 'functional' },
      seed: { type: 'string', default: '1' },
      'run-dir': { type: 'string' },
      keep: { type: 'boolean', default: false },
      outage: { type: 'string', default: LEDGER_OUTAGE },
      'startup-timeout-seconds': { type: 'string', default: String(DEFAULTS.startupTimeoutSeconds) },
      'recovery-timeout-seconds': { type: 'string', default: String(DEFAULTS.recoveryTimeoutSeconds) },
      'observe-timeout-seconds': { type: 'string', default: String(DEFAULTS.observeTimeoutSeconds) },
      'outage-after-completed': { type: 'string', default: String(DEFAULTS.outageAfterCompleted) },
      'outage-seconds': { type: 'string', default: String(computeMinimumOutageSeconds(scrapeIntervalSeconds)) },
      'workload-timeout-seconds': { type: 'string', default: String(DEFAULTS.workloadTimeoutSeconds) },
    },
  });
  const outage = parseOutageTarget(values.outage);
  return {
    profile: values.profile,
    seed: parseWholeNumber('seed', values.seed, 0),
    runDirectory: values['run-dir'],
    keep: values.keep,
    outage,
    startupTimeoutSeconds: parseWholeNumber('startup-timeout-seconds', values['startup-timeout-seconds'], 1),
    recoveryTimeoutSeconds: parseWholeNumber('recovery-timeout-seconds', values['recovery-timeout-seconds'], 1),
    observeTimeoutSeconds: parseWholeNumber('observe-timeout-seconds', values['observe-timeout-seconds'], 1),
    outageAfterCompleted: parseWholeNumber('outage-after-completed', values['outage-after-completed'], 1),
    outageSeconds: parseOutageSeconds(values['outage-seconds'], outage, scrapeIntervalSeconds),
    workloadTimeoutSeconds: parseWholeNumber('workload-timeout-seconds', values['workload-timeout-seconds'], 1),
  };
};
