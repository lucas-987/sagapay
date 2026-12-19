import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import {
  checkBalanceGauge,
  checkOutageSignal,
  checkSettledTransfers,
  checkSubmissionTrace,
  checkTransferLogs,
  checkUnsettledTransfers,
  describeFollowedTransfer,
  diagnoseOutage,
  followTransfer,
} from './chaos-diagnosis.mjs';

const scenarioTest = (id, title, body) => it(`${title} (${id})`, body);

const at = (seconds) => new Date(Date.UTC(2026, 0, 1, 10, 0, 0) + seconds * 1000);
const epochSeconds = (second) => at(second).getTime() / 1000;

// The ledger is stopped at 10:01:40, started again at 10:02:20 and healthy at 10:02:36.
const OUTAGE = { killedAt: at(100).toISOString(), restartedAt: at(140).toISOString(), readyAt: at(156).toISOString() };

const matrix = (...series) => ({
  status: 'success',
  data: { resultType: 'matrix', result: series.map((values) => ({ metric: {}, values: values.map(([second, value]) => [epochSeconds(second), String(value)]) })) },
});
const every = (from, to, value) => Array.from({ length: Math.floor((to - from) / 5) + 1 }, (_, index) => [from + index * 5, value]);

describe('checkOutageSignal', () => {
  scenarioTest('M6-S07', 'The ledger outage is signalled with its start and its end', () => {
    const up = matrix([...every(100, 105, 1), ...every(110, 140, 0), ...every(165, 200, 1)]);

    assert.deepEqual(checkOutageSignal({ up, outage: OUTAGE }), []);
  });

  it('reports a ledger that never shows down', () => {
    assert.deepEqual(checkOutageSignal({ up: matrix(every(100, 200, 1)), outage: OUTAGE }), [
      'the up series of the ledger never shows 0 after it was stopped',
    ]);
  });

  it('reports an answer without a series as a ledger that never shows down', () => {
    assert.deepEqual(checkOutageSignal({ up: matrix(), outage: OUTAGE }), ['the up series of the ledger never shows 0 after it was stopped']);
  });

  it('ignores a sample before the ledger was stopped', () => {
    const up = matrix([[90, 0], ...every(100, 105, 1), ...every(110, 140, 0), ...every(165, 200, 1)]);

    assert.deepEqual(checkOutageSignal({ up, outage: OUTAGE }), []);
  });

  it('reports a ledger that shows down more than 20 seconds after it was stopped', () => {
    const up = matrix([...every(100, 120, 1), ...every(125, 140, 0), ...every(165, 200, 1)]);

    assert.deepEqual(checkOutageSignal({ up, outage: OUTAGE }), [
      'the ledger shows down from 10:02:05, more than 20s after it was stopped at 10:01:40',
    ]);
  });

  it('accepts a ledger that shows down exactly 20 seconds after it was stopped', () => {
    const up = matrix([...every(100, 115, 1), ...every(120, 140, 0), ...every(165, 200, 1)]);

    assert.deepEqual(checkOutageSignal({ up, outage: OUTAGE }), []);
  });

  it('reports a ledger that never shows up again', () => {
    const up = matrix([...every(100, 105, 1), ...every(110, 200, 0)]);

    assert.deepEqual(checkOutageSignal({ up, outage: OUTAGE }), ['the up series of the ledger never shows 1 again after it was down']);
  });

  it('reports a ledger that shows up again before it was started again', () => {
    const up = matrix([...every(100, 105, 1), ...every(110, 125, 0), ...every(130, 200, 1)]);

    assert.deepEqual(checkOutageSignal({ up, outage: OUTAGE }), [
      'the ledger shows up again from 10:02:10, before it was started again at 10:02:20',
    ]);
  });

  it('reports a ledger that shows up again more than 20 seconds after it was ready', () => {
    const up = matrix([...every(100, 105, 1), ...every(110, 170, 0), ...every(180, 200, 1)]);

    assert.deepEqual(checkOutageSignal({ up, outage: OUTAGE }), [
      'the ledger shows up again from 10:03:00, more than 20s after it was ready at 10:02:36',
    ]);
  });
});

describe('checkBalanceGauge', () => {
  it('accepts a gauge that resumes after a gap only while the ledger was down', () => {
    const balance = matrix([...every(70, 105, 100), ...every(165, 200, 100)]);

    assert.deepEqual(checkBalanceGauge({ balance, outage: OUTAGE }), []);
  });

  it('accepts a gap that starts with the last scrape before the ledger was stopped', () => {
    const balance = matrix([...every(70, 95, 100), ...every(165, 200, 100)]);

    assert.deepEqual(checkBalanceGauge({ balance, outage: OUTAGE }), []);
  });

  it('accepts a gauge that shows no gap at all', () => {
    assert.deepEqual(checkBalanceGauge({ balance: matrix(every(70, 200, 100)), outage: OUTAGE }), []);
  });

  it('reports a gauge that does not resume after the ledger was ready again', () => {
    assert.deepEqual(checkBalanceGauge({ balance: matrix(every(70, 150, 100)), outage: OUTAGE }), [
      'the balance gauge has no sample after the ledger was ready again at 10:02:36',
    ]);
  });

  it('reports an answer without a series as a gauge that does not resume', () => {
    assert.deepEqual(checkBalanceGauge({ balance: matrix(), outage: OUTAGE }), [
      'the balance gauge has no sample after the ledger was ready again at 10:02:36',
    ]);
  });

  it('reports a gap before the ledger was stopped', () => {
    const balance = matrix([...every(60, 70, 100), ...every(85, 105, 100), ...every(165, 200, 100)]);

    assert.deepEqual(checkBalanceGauge({ balance, outage: OUTAGE }), [
      'the balance gauge has a gap from 10:01:10 to 10:01:25, outside the outage',
    ]);
  });

  it('reports a gap after the ledger was ready again', () => {
    const balance = matrix([...every(70, 105, 100), ...every(165, 180, 100), ...every(200, 210, 100)]);

    assert.deepEqual(checkBalanceGauge({ balance, outage: OUTAGE }), [
      'the balance gauge has a gap from 10:03:00 to 10:03:20, outside the outage',
    ]);
  });
});

describe('checkUnsettledTransfers', () => {
  it('accepts transfers waiting to settle that rise while the ledger is down and drain after', () => {
    const unsettled = matrix([...every(100, 105, 0), ...every(110, 150, 3), ...every(155, 200, 0)]);

    assert.deepEqual(checkUnsettledTransfers({ unsettled, outage: OUTAGE }), []);
  });

  it('reports a series that never rises above zero while the ledger was down', () => {
    const unsettled = matrix([...every(100, 150, 0), ...every(155, 200, 0)]);

    assert.deepEqual(checkUnsettledTransfers({ unsettled, outage: OUTAGE }), [
      'the transfers waiting to settle never rise above zero while the ledger was down',
    ]);
  });

  it('does not count a rise before the ledger was stopped or after it was ready again', () => {
    const unsettled = matrix([[95, 4], ...every(100, 150, 0), [160, 2], ...every(165, 200, 0)]);

    assert.deepEqual(checkUnsettledTransfers({ unsettled, outage: OUTAGE }), [
      'the transfers waiting to settle never rise above zero while the ledger was down',
    ]);
  });

  it('reports transfers still waiting to settle at the last sample', () => {
    const unsettled = matrix([...every(100, 150, 3), ...every(155, 200, 2)]);

    assert.deepEqual(checkUnsettledTransfers({ unsettled, outage: OUTAGE }), [
      'the transfers waiting to settle are 2 at 10:03:20, not zero after the run settled',
    ]);
  });

  it('reports an answer without a series', () => {
    assert.deepEqual(checkUnsettledTransfers({ unsettled: matrix(), outage: OUTAGE }), [
      'the transfers waiting to settle have no sample since the ledger was stopped',
    ]);
  });
});

describe('checkSettledTransfers', () => {
  it('accepts a settled transfers count that rises after the restart', () => {
    const settled = matrix([...every(100, 140, 10), ...every(145, 200, 15)]);

    assert.deepEqual(checkSettledTransfers({ settled, outage: OUTAGE }), []);
  });

  it('reports a count that does not rise after the ledger was started again', () => {
    const settled = matrix([...every(100, 140, 10), ...every(145, 200, 10)]);

    assert.deepEqual(checkSettledTransfers({ settled, outage: OUTAGE }), [
      'the settled transfers count does not rise after the ledger was started again at 10:02:20',
    ]);
  });

  it('reports a count that rises only before the ledger was started again', () => {
    const settled = matrix([...every(100, 120, 10), ...every(125, 200, 12)]);

    assert.deepEqual(checkSettledTransfers({ settled, outage: OUTAGE }), [
      'the settled transfers count does not rise after the ledger was started again at 10:02:20',
    ]);
  });

  it('reports an answer without a series', () => {
    assert.deepEqual(checkSettledTransfers({ settled: matrix(), outage: OUTAGE }), [
      'the settled transfers count has no sample since the ledger was stopped',
    ]);
  });
});

describe('the recovery of the run', () => {
  scenarioTest('M6-S10', 'The recovery of the run is visible after the outage', () => {
    const unsettled = matrix([...every(100, 105, 0), ...every(110, 150, 3), ...every(155, 200, 0)]);
    const settled = matrix([...every(100, 140, 10), ...every(145, 200, 15)]);
    const balance = matrix([...every(70, 105, 100), ...every(165, 200, 100)]);

    assert.deepEqual(checkUnsettledTransfers({ unsettled, outage: OUTAGE }), []);
    assert.deepEqual(checkSettledTransfers({ settled, outage: OUTAGE }), []);
    assert.deepEqual(checkBalanceGauge({ balance, outage: OUTAGE }), []);
  });
});

const SPAN = { status: {}, attributes: [] };
const trace = (...spans) => ({
  batches: spans.map(({ service, ...span }) => ({
    resource: { attributes: [{ key: 'service.name', value: { stringValue: service } }] },
    scopeSpans: [{ spans: [{ ...SPAN, ...span }] }],
  })),
});
const GATEWAY_SPAN = { service: 'api-gateway', name: 'http post', kind: 'SPAN_KIND_SERVER' };
const ORCHESTRATOR_SPAN = { service: 'transfer-orchestrator', name: 'http post /v1/transfers', kind: 'SPAN_KIND_SERVER' };
const ledgerCall = (method, failure) => ({
  service: 'transfer-orchestrator',
  name: `sagapay.ledger.v1.LedgerService/${method}`,
  kind: 'SPAN_KIND_CLIENT',
  ...failure,
});
const UNAVAILABLE = {
  status: { code: 'STATUS_CODE_ERROR', message: 'Connection refused' },
  attributes: [{ key: 'grpc.status_code', value: { stringValue: 'UNAVAILABLE' } }],
};
const REJECTED = {
  status: { code: 'STATUS_CODE_ERROR', message: 'CircuitBreaker is OPEN' },
  attributes: [{ key: 'circuit_breaker.rejected', value: { boolValue: true } }],
};
const DEADLINE_EXCEEDED = {
  status: { code: 'STATUS_CODE_ERROR' },
  attributes: [{ key: 'grpc.status_code', value: { stringValue: 'DEADLINE_EXCEEDED' } }],
};
const resumptionSpan = (second) => ({
  service: 'transfer-orchestrator',
  name: 'transfer-resumption',
  kind: 'SPAN_KIND_INTERNAL',
  startTimeUnixNano: String(BigInt(at(second).getTime()) * 1_000_000n),
});

const SUBMISSION_UNAVAILABLE = { traceId: 'submission-1', trace: trace(GATEWAY_SPAN, ORCHESTRATOR_SPAN, ledgerCall('PostTransfer', UNAVAILABLE)) };
const SUBMISSION_REJECTED = { traceId: 'submission-2', trace: trace(GATEWAY_SPAN, ORCHESTRATOR_SPAN, ledgerCall('ReserveFunds', REJECTED)) };
const SUBMISSION_UNFAILED = { traceId: 'submission-3', trace: trace(GATEWAY_SPAN, ORCHESTRATOR_SPAN, ledgerCall('ReserveFunds')) };
const RECOVERY_AT_RESERVATION = { traceId: 'recovery-r', trace: trace(resumptionSpan(165), ledgerCall('ReserveFunds'), ledgerCall('PostTransfer')) };
const RECOVERY_AT_POSTING = { traceId: 'recovery-p', trace: trace(resumptionSpan(170), ledgerCall('PostTransfer')) };
const RECOVERY_STILL_FAILING = { traceId: 'recovery-f', trace: trace(resumptionSpan(160), ledgerCall('ReserveFunds', UNAVAILABLE)) };

const affected = (transferId, submission, ...recoveries) => ({ transferId, submission, recoveries });

describe('followTransfer', () => {
  it('follows the first affected transfer whose submission trace shows a call the ledger left unavailable', () => {
    const transfers = [affected('t-1', SUBMISSION_UNFAILED, RECOVERY_AT_POSTING), affected('t-2', SUBMISSION_UNAVAILABLE, RECOVERY_AT_POSTING)];

    assert.deepEqual(followTransfer(transfers), {
      transferId: 't-2',
      submission: SUBMISSION_UNAVAILABLE,
      recovery: RECOVERY_AT_POSTING,
      stage: 'posting',
    });
  });

  it('follows a transfer whose submission trace shows a call the circuit breaker rejected', () => {
    assert.equal(followTransfer([affected('t-1', SUBMISSION_REJECTED, RECOVERY_AT_POSTING)]).transferId, 't-1');
  });

  it('does not take any other failure of a ledger call for the outage', () => {
    const otherFailure = { traceId: 'submission-4', trace: trace(GATEWAY_SPAN, ORCHESTRATOR_SPAN, ledgerCall('PostTransfer', DEADLINE_EXCEEDED)) };

    assert.equal(followTransfer([affected('t-1', otherFailure, RECOVERY_AT_POSTING)]), null);
  });

  it('skips a transfer whose submission trace was not found', () => {
    const transfers = [affected('t-1', null, RECOVERY_AT_POSTING), affected('t-2', SUBMISSION_REJECTED, RECOVERY_AT_POSTING)];

    assert.equal(followTransfer(transfers).transferId, 't-2');
  });

  it('prefers a transfer caught at the reservation to one caught at the posting that comes first', () => {
    const transfers = [affected('t-1', SUBMISSION_UNAVAILABLE, RECOVERY_AT_POSTING), affected('t-2', SUBMISSION_REJECTED, RECOVERY_AT_RESERVATION)];

    assert.deepEqual(followTransfer(transfers), {
      transferId: 't-2',
      submission: SUBMISSION_REJECTED,
      recovery: RECOVERY_AT_RESERVATION,
      stage: 'reservation',
    });
  });

  it('takes as the recovery the first trace of the transfer that holds a ledger call that succeeded', () => {
    const followed = followTransfer([affected('t-1', SUBMISSION_UNAVAILABLE, RECOVERY_STILL_FAILING, RECOVERY_AT_POSTING)]);

    assert.equal(followed.recovery, RECOVERY_AT_POSTING);
  });

  it('takes the earliest recovery trace whatever the order the traces are given in', () => {
    const followed = followTransfer([affected('t-1', SUBMISSION_UNAVAILABLE, RECOVERY_AT_POSTING, RECOVERY_AT_RESERVATION)]);

    assert.equal(followed.recovery, RECOVERY_AT_RESERVATION);
    assert.equal(followed.stage, 'reservation');
  });

  it('follows a transfer with no recovery trace last, with no stage', () => {
    const transfers = [affected('t-1', SUBMISSION_UNAVAILABLE), affected('t-2', SUBMISSION_REJECTED, RECOVERY_AT_POSTING)];

    assert.equal(followTransfer(transfers).transferId, 't-2');
    assert.deepEqual(followTransfer([transfers[0]]), { transferId: 't-1', submission: SUBMISSION_UNAVAILABLE, recovery: null, stage: null });
  });

  it('takes a transfer whose only recovery traces still fail for a transfer with no recovery', () => {
    assert.equal(followTransfer([affected('t-1', SUBMISSION_UNAVAILABLE, RECOVERY_STILL_FAILING)]).recovery, null);
  });

  it('follows no transfer among no affected transfer', () => {
    assert.equal(followTransfer([]), null);
  });
});

describe('describeFollowedTransfer', () => {
  it('names the transfer, its two traces and the stage the outage caught it at', () => {
    const followed = followTransfer([affected('t-1', SUBMISSION_UNAVAILABLE, RECOVERY_AT_RESERVATION)]);

    assert.deepEqual(describeFollowedTransfer(followed), {
      transferId: 't-1',
      submissionTraceId: 'submission-1',
      recoveryTraceId: 'recovery-r',
      stage: 'reservation',
    });
  });

  it('names no recovery trace of a transfer without one', () => {
    const followed = followTransfer([affected('t-1', SUBMISSION_UNAVAILABLE)]);

    assert.deepEqual(describeFollowedTransfer(followed), { transferId: 't-1', submissionTraceId: 'submission-1', recoveryTraceId: null, stage: null });
  });

  it('names no transfer when none was followed', () => {
    assert.equal(describeFollowedTransfer(null), null);
  });
});

describe('checkSubmissionTrace', () => {
  const followed = followTransfer([affected('t-1', SUBMISSION_UNAVAILABLE, RECOVERY_AT_POSTING)]);
  const transfers = [affected('t-1', SUBMISSION_UNAVAILABLE, RECOVERY_AT_POSTING)];

  scenarioTest('M6-S08', "The trace of an affected transfer's submission shows the ledger call that failed", () => {
    assert.deepEqual(checkSubmissionTrace({ transfers, followed }), []);
  });

  it('accepts a call the circuit breaker rejected as the failed ledger call', () => {
    const rejected = [affected('t-1', SUBMISSION_REJECTED)];

    assert.deepEqual(checkSubmissionTrace({ transfers: rejected, followed: followTransfer(rejected) }), []);
  });

  it('reports an outage that lists no affected transfer', () => {
    assert.deepEqual(checkSubmissionTrace({ transfers: [], followed: null }), ['the outage lists no affected transfer']);
  });

  it('reports no affected transfer whose submission trace shows a failed ledger call, with the traces found', () => {
    const noFailure = [affected('t-1', SUBMISSION_UNFAILED), affected('t-2', null), affected('t-3', null)];

    assert.deepEqual(checkSubmissionTrace({ transfers: noFailure, followed: null }), [
      'none of the 3 affected transfers listed has a submission trace that shows a failed call to the ledger (1 submission trace found)',
    ]);
  });

  it('reports a submission trace without the spans of the gateway', () => {
    const noGateway = { traceId: 'submission-5', trace: trace(ORCHESTRATOR_SPAN, ledgerCall('PostTransfer', UNAVAILABLE)) };
    const only = [affected('t-1', noGateway)];

    assert.deepEqual(checkSubmissionTrace({ transfers: only, followed: followTransfer(only) }), ['the trace submission-5 holds no span of api-gateway']);
  });

  it('reports a submission trace without the spans of the orchestrator', () => {
    const noOrchestrator = { traceId: 'submission-6', trace: trace(GATEWAY_SPAN, { ...ledgerCall('PostTransfer', UNAVAILABLE), service: 'api-gateway' }) };
    const only = [affected('t-1', noOrchestrator)];

    assert.deepEqual(checkSubmissionTrace({ transfers: only, followed: followTransfer(only) }), [
      'the trace submission-6 holds no span of transfer-orchestrator',
    ]);
  });
});

const logs = (...lines) => {
  const streams = new Map();
  for (const { service, second, message, traceId, transferId } of lines) {
    const labels = { service_name: service, ...(traceId === undefined ? {} : { trace_id: traceId }), ...(transferId === undefined ? {} : { transfer_id: transferId }) };
    const key = JSON.stringify(labels);
    streams.set(key, { stream: labels, values: [...(streams.get(key)?.values ?? []), [String(BigInt(at(second).getTime()) * 1_000_000n), message]] });
  }
  return { status: 'success', data: { resultType: 'streams', result: [...streams.values()] } };
};
const line = (service, second, message, ids = { traceId: 'submission-1', transferId: 't-1' }) => ({ service, second, message, ...ids });
const BY_ID = { transferId: 't-1' };

const TRACE_LOGS = logs(
  line('transfer-orchestrator', 90, 'transfer initiated'),
  line('transfer-orchestrator', 102, 'ledger unavailable, transfer stays cleared for the resumption job'),
);
const RECOVERY_LOGS_AT_POSTING = logs(
  line('transfer-orchestrator', 90, 'transfer initiated', BY_ID),
  line('fraud-detection-service', 95, 'fraud decision stored', BY_ID),
  line('transfer-orchestrator', 250, 'transfer posted', BY_ID),
  line('ledger-accounts-service', 250, 'transfer posted', BY_ID),
);
const RECOVERY_LOGS_AT_RESERVATION = logs(
  line('transfer-orchestrator', 90, 'transfer initiated', BY_ID),
  line('transfer-orchestrator', 250, 'funds reserved, transfer in screening', BY_ID),
  line('ledger-accounts-service', 250, 'funds reserved', BY_ID),
  line('fraud-detection-service', 252, 'fraud decision stored', BY_ID),
  line('transfer-orchestrator', 255, 'transfer posted', BY_ID),
  line('ledger-accounts-service', 255, 'transfer posted', BY_ID),
);

describe('checkTransferLogs', () => {
  const atPosting = followTransfer([affected('t-1', SUBMISSION_UNAVAILABLE, RECOVERY_AT_POSTING)]);
  const atReservation = followTransfer([affected('t-1', SUBMISSION_UNAVAILABLE, RECOVERY_AT_RESERVATION)]);
  const check = (followed, overrides = {}) =>
    checkTransferLogs({ followed, logs: { traceLogs: TRACE_LOGS, transferLogs: RECOVERY_LOGS_AT_POSTING, ...overrides }, outage: OUTAGE });

  scenarioTest('M6-S09', 'The logs of an affected transfer are found from its trace, and those of its recovery by its transfer id', () => {
    assert.deepEqual(check(atPosting), []);
    assert.deepEqual(check(atReservation, { transferLogs: RECOVERY_LOGS_AT_RESERVATION }), []);
  });

  it('reports no transfer to follow', () => {
    assert.deepEqual(checkTransferLogs({ followed: null, logs: null, outage: OUTAGE }), [
      'no transfer to follow: no affected transfer has a submission trace that shows a failed call to the ledger',
    ]);
  });

  it('reports a trace whose logs hold no line of the orchestrator', () => {
    const onlyLedger = logs(line('ledger-accounts-service', 91, 'funds reserved'));

    assert.deepEqual(check(atPosting, { traceLogs: onlyLedger }), ['Loki holds no transfer-orchestrator log of the trace submission-1']);
  });

  it('accepts a line of the orchestrator in the trace that does not carry the transfer id beside one that does', () => {
    const generic = logs(line('transfer-orchestrator', 90, 'transfer initiated'), line('transfer-orchestrator', 91, 'retrying', { traceId: 'submission-1' }));

    assert.deepEqual(check(atPosting, { traceLogs: generic }), []);
  });

  it('reports a trace whose lines of the orchestrator carry no transfer id', () => {
    const unnamed = logs(line('transfer-orchestrator', 91, 'retrying', { traceId: 'submission-1' }));

    assert.deepEqual(check(atPosting, { traceLogs: unnamed }), [
      'no transfer-orchestrator log of the trace submission-1 carries the transfer id t-1',
    ]);
  });

  it('reports a transfer with no recovery trace that holds a ledger call that succeeded', () => {
    const unrecovered = followTransfer([affected('t-1', SUBMISSION_UNAVAILABLE, RECOVERY_STILL_FAILING)]);

    assert.deepEqual(check(unrecovered), ['no transfer-resumption trace of the transfer t-1 holds a ledger call that succeeded']);
  });

  for (const service of ['transfer-orchestrator', 'ledger-accounts-service']) {
    it(`reports a transfer whose recovery left no log of ${service} after the ledger was ready again`, () => {
      const without = logs(
        line('transfer-orchestrator', 90, 'transfer initiated', BY_ID),
        line('ledger-accounts-service', 91, 'funds reserved', BY_ID),
        ...[line('transfer-orchestrator', 250, 'transfer posted', BY_ID), line('ledger-accounts-service', 250, 'transfer posted', BY_ID)].filter(
          (entry) => entry.service !== service,
        ),
      );

      assert.deepEqual(check(atPosting, { transferLogs: without }), [
        `Loki holds no ${service} log of the transfer t-1 written after the ledger was ready again at 10:02:36`,
      ]);
    });
  }

  it('does not require fraud to log the recovery of a transfer caught at the posting', () => {
    const noFraud = logs(
      line('transfer-orchestrator', 250, 'transfer posted', BY_ID),
      line('ledger-accounts-service', 250, 'transfer posted', BY_ID),
    );

    assert.deepEqual(check(atPosting, { transferLogs: noFraud }), []);
  });

  it('requires fraud to log the recovery of a transfer caught at the reservation, after the ledger was ready again', () => {
    const fraudBefore = logs(
      line('fraud-detection-service', 95, 'fraud decision stored', BY_ID),
      line('transfer-orchestrator', 250, 'transfer posted', BY_ID),
      line('ledger-accounts-service', 250, 'transfer posted', BY_ID),
    );

    assert.deepEqual(check(atReservation, { transferLogs: fraudBefore }), [
      'Loki holds no fraud-detection-service log of the transfer t-1 written after the ledger was ready again at 10:02:36',
    ]);
  });
});

describe('diagnoseOutage', () => {
  const UP = matrix([...every(100, 105, 1), ...every(110, 140, 0), ...every(165, 200, 1)]);
  const BALANCE = matrix([...every(70, 105, 100), ...every(165, 200, 100)]);
  const UNSETTLED = matrix([...every(100, 150, 3), ...every(155, 200, 0)]);
  const SETTLED = matrix([...every(100, 140, 10), ...every(145, 200, 15)]);
  const outage = { ...OUTAGE, affected: { count: 1, transfers: [{ id: 't-1', status: 'POSTED' }] } };
  const transfers = [affected('t-1', SUBMISSION_UNAVAILABLE, RECOVERY_AT_POSTING)];
  const telemetry = { up: UP, balance: BALANCE, unsettled: UNSETTLED, settled: SETTLED, transfers };
  const logsOfFollowed = { traceLogs: TRACE_LOGS, transferLogs: RECOVERY_LOGS_AT_POSTING };

  it('names each check by what it checks, with the violations of its steps', () => {
    assert.deepEqual(diagnoseOutage({ outage, telemetry, followed: followTransfer(transfers), logs: logsOfFollowed }), [
      { name: 'the ledger outage is signalled with its start and its end', violations: [] },
      { name: "the trace of an affected transfer's submission shows the ledger call that failed", violations: [] },
      { name: 'the logs of an affected transfer are found from its trace and by its transfer id', violations: [] },
      { name: 'the recovery of the run is visible after the outage', violations: [] },
    ]);
  });

  it('gathers the violations of the meters and of the balance gauge under the recovery', () => {
    const broken = { ...telemetry, balance: matrix(every(70, 150, 100)), unsettled: matrix(), settled: matrix() };

    const [, , , recovery] = diagnoseOutage({ outage, telemetry: broken, followed: null, logs: null });

    assert.deepEqual(recovery.violations, [
      'the transfers waiting to settle have no sample since the ledger was stopped',
      'the settled transfers count has no sample since the ledger was stopped',
      'the balance gauge has no sample after the ledger was ready again at 10:02:36',
    ]);
  });
});
