import { FRAUD_SERVICE, GATEWAY_SERVICE, LEDGER_SERVICE, ORCHESTRATOR_SERVICE, TRANSFER_RESUMPTION_SPAN } from './chaos-names.mjs';
import { MILLISECONDS_PER_SECOND, NANOSECONDS_PER_MILLISECOND } from './time-units.mjs';

// The attributes the services put on their spans, and the kind of the span of a call that goes out.
const CLIENT_SPAN_KIND = 'SPAN_KIND_CLIENT';
const GRPC_STATUS_ATTRIBUTE = 'grpc.status_code';
const UNAVAILABLE_STATUS = 'UNAVAILABLE';
const BREAKER_REJECTED_ATTRIBUTE = 'circuit_breaker.rejected';
const LEDGER_CALL_PREFIX = 'sagapay.ledger.v1.LedgerService/';
const RESERVATION_CALL = `${LEDGER_CALL_PREFIX}ReserveFunds`;
// A scrape of Prometheus (every 15 seconds) and a step of the queried series (5 seconds) both lag
// what they show.
const SIGNAL_TOLERANCE_SECONDS = 20;
const SIGNAL_TOLERANCE_MS = SIGNAL_TOLERANCE_SECONDS * MILLISECONDS_PER_SECOND;
const SAMPLE_STEP_MS = 5 * MILLISECONDS_PER_SECOND;

const formatTime = (date) => date.toISOString().slice(11, 19);

// The samples of the first series of a Prometheus answer; an answer with no series has none.
const readSamples = (answer) =>
  (answer.data.result[0]?.values ?? []).map(([seconds, value]) => ({ at: new Date(seconds * MILLISECONDS_PER_SECOND), value: Number(value) }));

const parseOutage = (outage) => ({
  killedAt: new Date(outage.killedAt),
  restartedAt: new Date(outage.restartedAt),
  readyAt: new Date(outage.readyAt),
});

export const checkOutageSignal = ({ up, outage }) => {
  const { killedAt, restartedAt, readyAt } = parseOutage(outage);
  const samples = readSamples(up).filter(({ at }) => at >= killedAt);
  const down = samples.find(({ value }) => value === 0);
  if (down === undefined) {
    return ['the up series of the ledger never shows 0 after it was stopped'];
  }
  const violations = [];
  if (down.at.getTime() - killedAt.getTime() > SIGNAL_TOLERANCE_MS) {
    violations.push(
      `the ledger shows down from ${formatTime(down.at)}, more than ${SIGNAL_TOLERANCE_SECONDS}s after it was stopped at ${formatTime(killedAt)}`,
    );
  }
  const upAgain = samples.find(({ at, value }) => at > down.at && value === 1);
  if (upAgain === undefined) {
    return [...violations, 'the up series of the ledger never shows 1 again after it was down'];
  }
  if (upAgain.at < restartedAt) {
    violations.push(`the ledger shows up again from ${formatTime(upAgain.at)}, before it was started again at ${formatTime(restartedAt)}`);
  }
  if (upAgain.at.getTime() - readyAt.getTime() > SIGNAL_TOLERANCE_MS) {
    violations.push(
      `the ledger shows up again from ${formatTime(upAgain.at)}, more than ${SIGNAL_TOLERANCE_SECONDS}s after it was ready at ${formatTime(readyAt)}`,
    );
  }
  return violations;
};

// A series shows a gap where two samples are further apart than a step. The outage is allowed one: from
// the last scrape before the stop to the first one after the ledger was ready again.
export const checkBalanceGauge = ({ balance, outage }) => {
  const { killedAt, readyAt } = parseOutage(outage);
  const samples = readSamples(balance);
  const violations = [];
  if (!samples.some(({ at }) => at >= readyAt)) {
    violations.push(`the balance gauge has no sample after the ledger was ready again at ${formatTime(readyAt)}`);
  }
  for (let index = 1; index < samples.length; index += 1) {
    const [before, after] = [samples[index - 1].at, samples[index].at];
    const isGap = after.getTime() - before.getTime() > SAMPLE_STEP_MS;
    const isInOutage = before.getTime() >= killedAt.getTime() - SIGNAL_TOLERANCE_MS && after.getTime() <= readyAt.getTime() + SIGNAL_TOLERANCE_MS;
    if (isGap && !isInOutage) {
      violations.push(`the balance gauge has a gap from ${formatTime(before)} to ${formatTime(after)}, outside the outage`);
    }
  }
  return violations;
};

const readSpans = (trace) =>
  trace.batches.flatMap(({ resource, scopeSpans }) => {
    const service = resource.attributes.find(({ key }) => key === 'service.name')?.value.stringValue;
    return scopeSpans.flatMap(({ spans }) => spans.map((span) => ({ ...span, service })));
  });

const readAttribute = ({ attributes = [] }, key) => {
  const value = attributes.find((attribute) => attribute.key === key)?.value;
  return value?.stringValue ?? value?.boolValue;
};

const isLedgerCall = ({ kind, name }) => kind === CLIENT_SPAN_KIND && name.startsWith(LEDGER_CALL_PREFIX);
const isFailed = ({ status }) => status?.code === 'STATUS_CODE_ERROR';

// A call the outage made fail either went out and met a ledger that was unavailable, or was refused by the
// circuit breaker of the orchestrator before it went out.
const isFailedLedgerCall = (span) =>
  isLedgerCall(span) && isFailed(span) && (readAttribute(span, GRPC_STATUS_ATTRIBUTE) === UNAVAILABLE_STATUS || readAttribute(span, BREAKER_REJECTED_ATTRIBUTE) === true);

const isSucceededLedgerCall = (span) => isLedgerCall(span) && !isFailed(span);

// The lines of a Loki answer in the order they were written. The service, the trace and the transfer are
// labels or structured metadata of the stream, and the line is the message.
const parseLogLines = (answer) =>
  answer.data.result
    .flatMap(({ stream, values }) =>
      values.map(([nanoseconds, message]) => ({
        service: stream.service_name,
        at: new Date(Number(BigInt(nanoseconds) / NANOSECONDS_PER_MILLISECOND)),
        message,
        traceId: stream.trace_id,
        transferId: stream.transfer_id,
      })),
    )
    .sort((first, second) => first.at - second.at);

const NO_FAILED_SUBMISSION = 'no affected transfer has a submission trace that shows a failed call to the ledger';

const startOf = (trace) => BigInt(readSpans(trace).find(({ name }) => name === TRANSFER_RESUMPTION_SPAN).startTimeUnixNano);

// The trace of a transfer's recovery is the first of its own traces, by start time, that holds a ledger
// call that succeeded: the retries before it met a ledger that was not ready yet. Tempo does not promise
// the order of its search. A transfer the outage caught at its
// reservation is reserved again in it, then screened by fraud; one caught at its posting is only posted.
const describeRecovery = (recoveries) => {
  const chronological = [...recoveries].sort((first, second) => (startOf(first.trace) < startOf(second.trace) ? -1 : 1));
  const recovery = chronological.find(({ trace }) => readSpans(trace).some(isSucceededLedgerCall));
  if (recovery === undefined) {
    return { recovery: null, stage: null };
  }
  const isReservation = readSpans(recovery.trace).some((span) => isSucceededLedgerCall(span) && span.name === RESERVATION_CALL);
  return { recovery, stage: isReservation ? 'reservation' : 'posting' };
};

const STAGE_PREFERENCE = ['reservation', 'posting', null];

// The transfer to follow among the affected ones, in the order given: one whose submission trace shows a
// failed ledger call, caught at its reservation when the run has one, otherwise at its posting. A transfer
// is not asked to have been caught at the reservation: which transfers the outage catches depends on the
// timing of the run.
export const followTransfer = (transfers) => {
  const candidates = transfers
    .filter(({ submission }) => submission !== null && readSpans(submission.trace).some(isFailedLedgerCall))
    .map(({ transferId, submission, recoveries }) => ({ transferId, submission, ...describeRecovery(recoveries) }));
  for (const stage of STAGE_PREFERENCE) {
    const found = candidates.find((candidate) => candidate.stage === stage);
    if (found !== undefined) {
      return found;
    }
  }
  return null;
};

export const describeFollowedTransfer = (followed) =>
  followed === null
    ? null
    : {
        transferId: followed.transferId,
        submissionTraceId: followed.submission.traceId,
        recoveryTraceId: followed.recovery?.traceId ?? null,
        stage: followed.stage,
      };

export const checkSubmissionTrace = ({ transfers, followed }) => {
  if (transfers.length === 0) {
    return ['the outage lists no affected transfer'];
  }
  if (followed === null) {
    const found = transfers.filter(({ submission }) => submission !== null).length;
    return [
      `none of the ${transfers.length} affected transfers listed has a submission trace that shows a failed call to the ledger (${found} submission trace${found === 1 ? '' : 's'} found)`,
    ];
  }
  const services = new Set(readSpans(followed.submission.trace).map(({ service }) => service));
  return [GATEWAY_SERVICE, ORCHESTRATOR_SERVICE]
    .filter((service) => !services.has(service))
    .map((service) => `the trace ${followed.submission.traceId} holds no span of ${service}`);
};

const checkTraceLogs = ({ traceId, transferId, traceLogs }) => {
  const lines = parseLogLines(traceLogs).filter(({ service }) => service === ORCHESTRATOR_SERVICE);
  if (lines.length === 0) {
    return [`Loki holds no ${ORCHESTRATOR_SERVICE} log of the trace ${traceId}`];
  }
  // A trace also holds generic lines of the request handling, which name no transfer.
  return lines.some((entry) => entry.transferId === transferId)
    ? []
    : [`no ${ORCHESTRATOR_SERVICE} log of the trace ${traceId} carries the transfer id ${transferId}`];
};

// The orchestrator and the ledger write the recovery of every transfer; fraud writes it only when the
// recovery goes through its screening, that is for a transfer caught at its reservation.
const checkRecoveryLogs = ({ transferId, stage, transferLogs, readyAt }) => {
  const lines = parseLogLines(transferLogs);
  const services = stage === 'reservation' ? [ORCHESTRATOR_SERVICE, LEDGER_SERVICE, FRAUD_SERVICE] : [ORCHESTRATOR_SERVICE, LEDGER_SERVICE];
  return services
    .filter((service) => !lines.some((entry) => entry.service === service && entry.at >= readyAt))
    .map((service) => `Loki holds no ${service} log of the transfer ${transferId} written after the ledger was ready again at ${formatTime(readyAt)}`);
};

export const checkTransferLogs = ({ followed, logs, outage }) => {
  if (followed === null) {
    return [`no transfer to follow: ${NO_FAILED_SUBMISSION}`];
  }
  const { transferId, submission, recovery, stage } = followed;
  return [
    ...checkTraceLogs({ traceId: submission.traceId, transferId, traceLogs: logs.traceLogs }),
    ...(recovery === null ? [`no transfer-resumption trace of the transfer ${transferId} holds a ledger call that succeeded`] : []),
    ...checkRecoveryLogs({ transferId, stage, transferLogs: logs.transferLogs, readyAt: parseOutage(outage).readyAt }),
  ];
};

const NO_SAMPLE = (meter) => `${meter} have no sample since the ledger was stopped`;

// The backlog is not zero while the ledger is down, and is back to zero when the run has settled.
export const checkUnsettledTransfers = ({ unsettled, outage }) => {
  const { killedAt, readyAt } = parseOutage(outage);
  const samples = readSamples(unsettled);
  if (samples.length === 0) {
    return [NO_SAMPLE('the transfers waiting to settle')];
  }
  const violations = [];
  if (!samples.some(({ at, value }) => at >= killedAt && at <= readyAt && value > 0)) {
    violations.push('the transfers waiting to settle never rise above zero while the ledger was down');
  }
  const last = samples.at(-1);
  if (last.value !== 0) {
    violations.push(`the transfers waiting to settle are ${last.value} at ${formatTime(last.at)}, not zero after the run settled`);
  }
  return violations;
};

// The count of settled transfers only grows: it grows after the ledger was started again.
export const checkSettledTransfers = ({ settled, outage }) => {
  const { restartedAt } = parseOutage(outage);
  const samples = readSamples(settled);
  if (samples.length === 0) {
    return ['the settled transfers count has no sample since the ledger was stopped'];
  }
  const atRestart = samples.findLast(({ at }) => at <= restartedAt) ?? samples[0];
  return samples.at(-1).value > atRestart.value ? [] : [`the settled transfers count does not rise after the ledger was started again at ${formatTime(restartedAt)}`];
};

// A check holds when it has no violation.
export const diagnoseOutage = ({ outage, telemetry, followed, logs }) => [
  {
    name: 'the ledger outage is signalled with its start and its end',
    violations: checkOutageSignal({ up: telemetry.up, outage }),
  },
  {
    name: "the trace of an affected transfer's submission shows the ledger call that failed",
    violations: checkSubmissionTrace({ transfers: telemetry.transfers, followed }),
  },
  {
    name: 'the logs of an affected transfer are found from its trace and by its transfer id',
    violations: checkTransferLogs({ followed, logs, outage }),
  },
  {
    name: 'the recovery of the run is visible after the outage',
    violations: [
      ...checkUnsettledTransfers({ unsettled: telemetry.unsettled, outage }),
      ...checkSettledTransfers({ settled: telemetry.settled, outage }),
      ...checkBalanceGauge({ balance: telemetry.balance, outage }),
    ],
  },
];
