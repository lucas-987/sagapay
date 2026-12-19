import { ORCHESTRATOR_SERVICE, TRANSFER_RESUMPTION_SPAN } from './chaos-names.mjs';
import { MILLISECONDS_PER_SECOND, NANOSECONDS_PER_MILLISECOND } from './time-units.mjs';

// What the operator reads in Grafana, read through the HTTP API of Grafana and its provisioned data
// sources: the answers are returned as the backends gave them, and chaos-diagnosis.mjs reads them.
const REQUEST_TIMEOUT_MS = 30_000;
const SAMPLE_STEP_SECONDS = 5;
const TRACE_LIMIT = 20;
const NOT_FOUND = 404;
// The provisioned data sources of Grafana, by the uid the provisioning gives them.
const PROMETHEUS = 'prometheus';
const TEMPO = 'tempo';
const LOKI = 'loki';
// The log message the orchestrator writes when it creates a transfer, and the attribute of the resumption
// span that holds the transfer's id.
const TRANSFER_INITIATED_MESSAGE = 'transfer initiated';
const TRANSFER_ID_ATTRIBUTE = 'transfer.id';
const LOG_LIMIT = 1000;
// The balance gauge is read from before the outage, to show the gauge that went on before the gap.
const BALANCE_LEAD_SECONDS = 30;

const toSeconds = (date) => Math.floor(date.getTime() / MILLISECONDS_PER_SECOND);
const toNanoseconds = (date) => String(BigInt(date.getTime()) * NANOSECONDS_PER_MILLISECOND);

const readJson = async ({ grafanaUrl, datasource, path, parameters, fetchJson }) => {
  const url = `${grafanaUrl}/api/datasources/proxy/uid/${datasource}/${path}?${new URLSearchParams(parameters)}`;
  const response = await fetchJson(url, { signal: AbortSignal.timeout(REQUEST_TIMEOUT_MS) });
  if (!response.ok) {
    throw Object.assign(new Error(`Grafana answered ${response.status} to ${datasource}/${path}: ${await response.text()}`), {
      status: response.status,
    });
  }
  return response.json();
};

const queryRange = ({ grafanaUrl, fetchJson, query, from, to }) =>
  readJson({
    grafanaUrl,
    fetchJson,
    datasource: PROMETHEUS,
    path: 'api/v1/query_range',
    parameters: { query, start: toSeconds(from), end: toSeconds(to), step: SAMPLE_STEP_SECONDS },
  });

export const readLedgerUp = ({ grafanaUrl, from, to, fetchJson = fetch }) =>
  queryRange({ grafanaUrl, fetchJson, query: 'up{job="ledger-accounts-service"}', from, to });

export const readBalanceGauge = ({ grafanaUrl, from, to, fetchJson = fetch }) =>
  queryRange({ grafanaUrl, fetchJson, query: 'balance_accounts', from, to });

// The meters of the orchestrator, read as the Saga view reads them: the backlog takes the maximum over the
// instances because each of them reads the same table.
export const readUnsettledTransfers = ({ grafanaUrl, from, to, fetchJson = fetch }) =>
  queryRange({ grafanaUrl, fetchJson, query: `sum(max by (status) (transfer_unsettled{application="${ORCHESTRATOR_SERVICE}"}))`, from, to });

export const readSettledTransfers = ({ grafanaUrl, from, to, fetchJson = fetch }) =>
  queryRange({ grafanaUrl, fetchJson, query: `sum(transfer_settled_total{application="${ORCHESTRATOR_SERVICE}"})`, from, to });

export const searchResumptionTraces = ({ grafanaUrl, transferId, from, to, fetchJson = fetch }) =>
  readJson({
    grafanaUrl,
    fetchJson,
    datasource: TEMPO,
    path: 'api/search',
    parameters: {
      q: `{ name = "${TRANSFER_RESUMPTION_SPAN}" && span.${TRANSFER_ID_ATTRIBUTE} = "${transferId}" }`,
      start: toSeconds(from),
      end: toSeconds(to),
      limit: TRACE_LIMIT,
    },
  });

export const readTrace = ({ grafanaUrl, traceId, fetchJson = fetch }) =>
  readJson({ grafanaUrl, fetchJson, datasource: TEMPO, path: `api/traces/${traceId}`, parameters: {} });

// Loki cuts a read at its limit and keeps the oldest lines, so a read that reaches the limit may have lost the
// lines of the recovery, the latest ones: it fails rather than let a check conclude from them.
export const queryLogs = async ({ grafanaUrl, query, from, to, fetchJson = fetch }) => {
  const answer = await readJson({
    grafanaUrl,
    fetchJson,
    datasource: LOKI,
    path: 'loki/api/v1/query_range',
    parameters: { query, start: toNanoseconds(from), end: toNanoseconds(to), limit: LOG_LIMIT, direction: 'forward' },
  });
  const lineCount = answer.data.result.reduce((count, { values }) => count + values.length, 0);
  if (lineCount >= LOG_LIMIT) {
    throw new Error(`Loki returned ${lineCount} lines to ${query}, the limit of a read: the logs may be cut`);
  }
  return answer;
};

const logsOf = ({ grafanaUrl, fetchJson, service, filter, from, to }) =>
  queryLogs({ grafanaUrl, fetchJson, query: `{service_name${service === undefined ? '=~".+"' : `="${service}"`}} ${filter}`, from, to });

// The logs of a trace, in every service.
export const readTraceLogs = ({ grafanaUrl, traceId, from, to, fetchJson = fetch }) =>
  logsOf({ grafanaUrl, fetchJson, filter: `| trace_id="${traceId}"`, from, to });

// The logs of a transfer, in every service, found by its id.
export const readTransferLogs = ({ grafanaUrl, transferId, from, to, fetchJson = fetch }) =>
  logsOf({ grafanaUrl, fetchJson, filter: `| transfer_id="${transferId}"`, from, to });

// A trace the logs name may not have reached Tempo yet: it is then not found, and read again later.
const readStoredTrace = async ({ traceId, ...reading }) => {
  try {
    return { traceId, trace: await readTrace({ ...reading, traceId }) };
  } catch (error) {
    if (error.status === NOT_FOUND) {
      return null;
    }
    throw error;
  }
};

const mapTracesByTransfer = (answer) => new Map(answer.data.result.map(({ stream }) => [stream.transfer_id, stream.trace_id]));

// What Grafana shows of a run in which the ledger was stopped: the ledger target, the balance gauge and the
// meters of the transfers in Prometheus, and for each transfer the outage affected, the trace of its
// submission, found from the log line that created it, and the traces in which the resumption job retried it.
export const readOutageTelemetry = async ({ grafanaUrl, runStart, outage, now, fetchJson = fetch }) => {
  const [killedAt, restartedAt] = [new Date(outage.killedAt), new Date(outage.restartedAt)];
  const to = now();
  const reading = { grafanaUrl, fetchJson };
  const affectedIds = outage.affected.transfers.map(({ id }) => id);
  const submissionTraceIds = mapTracesByTransfer(
    await logsOf({ ...reading, service: ORCHESTRATOR_SERVICE, filter: `|= "${TRANSFER_INITIATED_MESSAGE}" | transfer_id=~"${affectedIds.join('|')}"`, from: runStart, to }),
  );
  const readTransfer = async (transferId) => {
    const submissionTraceId = submissionTraceIds.get(transferId);
    const { traces } = await searchResumptionTraces({ ...reading, transferId, from: restartedAt, to });
    return {
      transferId,
      submission: submissionTraceId === undefined ? null : await readStoredTrace({ ...reading, traceId: submissionTraceId }),
      recoveries: (await Promise.all(traces.map(({ traceID: traceId }) => readStoredTrace({ ...reading, traceId })))).filter((recovery) => recovery !== null),
    };
  };
  return {
    up: await readLedgerUp({ ...reading, from: killedAt, to }),
    balance: await readBalanceGauge({ ...reading, from: new Date(killedAt.getTime() - BALANCE_LEAD_SECONDS * MILLISECONDS_PER_SECOND), to }),
    unsettled: await readUnsettledTransfers({ ...reading, from: killedAt, to }),
    settled: await readSettledTransfers({ ...reading, from: killedAt, to }),
    transfers: await Promise.all(affectedIds.map(readTransfer)),
  };
};
