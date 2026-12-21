const MILLISECONDS_PER_SECOND = 1000;
const RATE_DECIMALS = 100;

const roundRate = (value) => Math.round(value * RATE_DECIMALS) / RATE_DECIMALS;
const getSeconds = (from, to) => (to.getTime() - from.getTime()) / MILLISECONDS_PER_SECOND;
const getRate = (count, seconds) => (seconds > 0 ? roundRate(count / seconds) : null);

// k6 writes a metric's statistics under `values`, or at the metric's own level in its newer summaries.
const readMetricValues = (summary, name) => {
  const metric = summary.metrics[name];
  return metric === undefined ? undefined : (metric.values ?? metric);
};

const getLatency = (summary) => {
  const values = readMetricValues(summary, 'http_req_duration');
  return values === undefined ? null : { average: roundRate(values.avg), p95: roundRate(values['p(95)']), max: roundRate(values.max) };
};

// The consumer lag of fraud detection is read in Grafana, not by this command.
export const computePerformance = ({ summary, workloadStartedAt, workloadEndedAt, settledAt, completedTransfers, postings }) => {
  const workloadSeconds = getSeconds(workloadStartedAt, workloadEndedAt);
  const settledAfterSeconds = getSeconds(workloadStartedAt, settledAt);
  const transfersAccepted = readMetricValues(summary, 'transfers_accepted')?.count ?? 0;
  return {
    workloadSeconds,
    settledAfterSeconds,
    transfersAccepted,
    acceptedPerSecond: getRate(transfersAccepted, workloadSeconds),
    transfersCompleted: completedTransfers,
    completedPerSecond: getRate(completedTransfers, settledAfterSeconds),
    postings,
    postingsPerSecond: getRate(postings, settledAfterSeconds),
    latencyMs: getLatency(summary),
    consumerLag: null,
  };
};

export const describeMachine = ({ os, nodeVersion, k6Image }) => ({
  platform: os.platform(),
  release: os.release(),
  arch: os.arch(),
  cpuModel: os.cpus()[0].model,
  cpuCount: os.cpus().length,
  memoryBytes: os.totalmem(),
  nodeVersion,
  k6Image,
});
