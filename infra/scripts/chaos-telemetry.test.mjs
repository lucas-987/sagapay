import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import {
  queryLogs,
  readBalanceGauge,
  readLedgerUp,
  readOutageTelemetry,
  readSettledTransfers,
  readTrace,
  readTraceLogs,
  readTransferLogs,
  readUnsettledTransfers,
  searchResumptionTraces,
} from './chaos-telemetry.mjs';

const GRAFANA = 'http://127.0.0.1:3000';
const FROM = new Date('2026-01-01T10:00:00.000Z');
const TO = new Date('2026-01-01T10:05:00.000Z');

const recorder = (answer = {}) => {
  const urls = [];
  const fetchJson = async (url) => {
    urls.push(new URL(url));
    return { ok: true, json: async () => (typeof answer === 'function' ? answer(new URL(url)) : answer) };
  };
  return { urls, fetchJson };
};

const NO_LOGS = { data: { result: [] } };
const logsOf = (count) => ({ data: { result: [{ stream: {}, values: Array.from({ length: count }, () => ['1', 'line']) }] } });

describe('the readings of Grafana', () => {
  it('reads the up series of the ledger from Prometheus, a sample every 5 seconds', async () => {
    const { urls, fetchJson } = recorder({ data: 'up' });

    assert.deepEqual(await readLedgerUp({ grafanaUrl: GRAFANA, from: FROM, to: TO, fetchJson }), { data: 'up' });
    assert.equal(urls[0].origin + urls[0].pathname, `${GRAFANA}/api/datasources/proxy/uid/prometheus/api/v1/query_range`);
    assert.deepEqual(Object.fromEntries(urls[0].searchParams), {
      query: 'up{job="ledger-accounts-service"}',
      start: '1767261600',
      end: '1767261900',
      step: '5',
    });
  });

  it('reads the balance gauge from Prometheus', async () => {
    const { urls, fetchJson } = recorder();

    await readBalanceGauge({ grafanaUrl: GRAFANA, from: FROM, to: TO, fetchJson });

    assert.equal(urls[0].searchParams.get('query'), 'balance_accounts');
  });

  it('reads the transfers waiting to settle from Prometheus, summed over the states of the orchestrator', async () => {
    const { urls, fetchJson } = recorder();

    await readUnsettledTransfers({ grafanaUrl: GRAFANA, from: FROM, to: TO, fetchJson });

    assert.equal(urls[0].searchParams.get('query'), 'sum(max by (status) (transfer_unsettled{application="transfer-orchestrator"}))');
  });

  it('reads the count of settled transfers from Prometheus, summed over the outcomes of the orchestrator', async () => {
    const { urls, fetchJson } = recorder();

    await readSettledTransfers({ grafanaUrl: GRAFANA, from: FROM, to: TO, fetchJson });

    assert.equal(urls[0].searchParams.get('query'), 'sum(transfer_settled_total{application="transfer-orchestrator"})');
  });

  it('searches Tempo for the resumption traces of a transfer, by its id, in the period', async () => {
    const { urls, fetchJson } = recorder();

    await searchResumptionTraces({ grafanaUrl: GRAFANA, transferId: 't-1', from: FROM, to: TO, fetchJson });

    assert.equal(urls[0].origin + urls[0].pathname, `${GRAFANA}/api/datasources/proxy/uid/tempo/api/search`);
    assert.deepEqual(Object.fromEntries(urls[0].searchParams), {
      q: '{ name = "transfer-resumption" && span.transfer.id = "t-1" }',
      start: '1767261600',
      end: '1767261900',
      limit: '20',
    });
  });

  it('reads a trace from Tempo by its id', async () => {
    const { urls, fetchJson } = recorder();

    await readTrace({ grafanaUrl: GRAFANA, traceId: 'abc', fetchJson });

    assert.equal(urls[0].pathname, '/api/datasources/proxy/uid/tempo/api/traces/abc');
  });

  it('reads the logs of Loki between two instants in nanoseconds, oldest first', async () => {
    const { urls, fetchJson } = recorder(NO_LOGS);

    await queryLogs({ grafanaUrl: GRAFANA, query: '{service_name="x"}', from: FROM, to: TO, fetchJson });

    assert.equal(urls[0].pathname, '/api/datasources/proxy/uid/loki/loki/api/v1/query_range');
    assert.deepEqual(Object.fromEntries(urls[0].searchParams), {
      query: '{service_name="x"}',
      start: '1767261600000000000',
      end: '1767261900000000000',
      limit: '1000',
      direction: 'forward',
    });
  });

  it('returns the lines of Loki when they stay under the limit of a read', async () => {
    const { fetchJson } = recorder(logsOf(999));

    assert.deepEqual(await queryLogs({ grafanaUrl: GRAFANA, query: '{service_name="x"}', from: FROM, to: TO, fetchJson }), logsOf(999));
  });

  it('fails when Loki returns as many lines as the limit, as the logs may be cut', async () => {
    const { fetchJson } = recorder(logsOf(1000));

    await assert.rejects(queryLogs({ grafanaUrl: GRAFANA, query: '{service_name="x"}', from: FROM, to: TO, fetchJson }), {
      message: 'Loki returned 1000 lines to {service_name="x"}, the limit of a read: the logs may be cut',
    });
  });

  it('reads the logs of a trace in every service', async () => {
    const { urls, fetchJson } = recorder(NO_LOGS);

    await readTraceLogs({ grafanaUrl: GRAFANA, traceId: 'abc', from: FROM, to: TO, fetchJson });

    assert.equal(urls[0].searchParams.get('query'), '{service_name=~".+"} | trace_id="abc"');
  });

  it('reads the logs of a transfer in every service', async () => {
    const { urls, fetchJson } = recorder(NO_LOGS);

    await readTransferLogs({ grafanaUrl: GRAFANA, transferId: 't-1', from: FROM, to: TO, fetchJson });

    assert.equal(urls[0].searchParams.get('query'), '{service_name=~".+"} | transfer_id="t-1"');
  });

  it('names the data source, the path and the status when Grafana refuses', async () => {
    const fetchJson = async () => ({ ok: false, status: 502, text: async () => 'bad gateway' });

    await assert.rejects(readTrace({ grafanaUrl: GRAFANA, traceId: 'abc', fetchJson }), {
      message: 'Grafana answered 502 to tempo/api/traces/abc: bad gateway',
    });
  });
});

describe('readOutageTelemetry', () => {
  const OUTAGE = {
    killedAt: '2026-01-01T10:01:40.000Z',
    restartedAt: '2026-01-01T10:02:20.000Z',
    readyAt: '2026-01-01T10:02:36.000Z',
    affected: { count: 2, transfers: [{ id: 'transfer-1', status: 'POSTED' }, { id: 'transfer-2', status: 'POSTED' }] },
  };
  const initiated = (...pairs) => ({
    data: { result: pairs.map(([transferId, traceId]) => ({ stream: { transfer_id: transferId, trace_id: traceId }, values: [] })) },
  });
  // Tempo holds the traces named by the logs of the submissions and the resumption traces searched for.
  const answers = ({ submissions, resumptions = {}, missing = [] }) => (url) => {
    const query = url.searchParams.get('query') ?? url.searchParams.get('q');
    if (url.pathname.endsWith('/loki/api/v1/query_range')) {
      return query.includes('transfer initiated') ? initiated(...submissions) : {};
    }
    if (url.pathname.endsWith('/api/search')) {
      const transferId = /transfer\.id = "([^"]+)"/.exec(query)[1];
      return { traces: (resumptions[transferId] ?? []).map((traceID) => ({ traceID })) };
    }
    if (url.pathname.includes('/api/traces/')) {
      return { traceId: url.pathname.split('/').pop() };
    }
    return { from: query };
  };
  const read = (answer, fetchOverride) => {
    const { urls, fetchJson } = recorder(answer);
    return { urls, reading: readOutageTelemetry({ grafanaUrl: GRAFANA, runStart: FROM, outage: OUTAGE, now: () => TO, fetchJson: fetchOverride?.(fetchJson) ?? fetchJson }) };
  };

  it('reads the signals of the outage, then each affected transfer with its submission trace and its resumption traces', async () => {
    const { urls, reading } = read(
      answers({ submissions: [['transfer-1', 'sub-1'], ['transfer-2', 'sub-2']], resumptions: { 'transfer-1': ['res-1', 'res-2'], 'transfer-2': ['res-3'] } }),
    );

    const telemetry = await reading;

    assert.deepEqual(Object.keys(telemetry), ['up', 'balance', 'unsettled', 'settled', 'transfers']);
    assert.deepEqual(telemetry.transfers, [
      {
        transferId: 'transfer-1',
        submission: { traceId: 'sub-1', trace: { traceId: 'sub-1' } },
        recoveries: [
          { traceId: 'res-1', trace: { traceId: 'res-1' } },
          { traceId: 'res-2', trace: { traceId: 'res-2' } },
        ],
      },
      {
        transferId: 'transfer-2',
        submission: { traceId: 'sub-2', trace: { traceId: 'sub-2' } },
        recoveries: [{ traceId: 'res-3', trace: { traceId: 'res-3' } }],
      },
    ]);
    const query = (name) => urls.find((url) => url.searchParams.get('query') === name);
    const killed = String(new Date(OUTAGE.killedAt).getTime() / 1000);
    assert.equal(query('up{job="ledger-accounts-service"}').searchParams.get('start'), killed);
    assert.equal(query('balance_accounts').searchParams.get('start'), String(new Date(OUTAGE.killedAt).getTime() / 1000 - 30));
    assert.equal(query('sum(max by (status) (transfer_unsettled{application="transfer-orchestrator"}))').searchParams.get('start'), killed);
    assert.equal(query('sum(transfer_settled_total{application="transfer-orchestrator"})').searchParams.get('start'), killed);
  });

  it('finds the submission traces in the "transfer initiated" logs of the affected transfers since the run began', async () => {
    const { urls, reading } = read(answers({ submissions: [] }));

    await reading;

    const logs = urls.find((url) => url.searchParams.get('query')?.includes('transfer initiated'));
    assert.equal(logs.searchParams.get('query'), '{service_name="transfer-orchestrator"} |= "transfer initiated" | transfer_id=~"transfer-1|transfer-2"');
    assert.equal(logs.searchParams.get('start'), '1767261600000000000');
  });

  it('searches the resumption traces of a transfer from when the ledger was started again', async () => {
    const { urls, reading } = read(answers({ submissions: [] }));

    await reading;

    const search = urls.find((url) => url.searchParams.get('q')?.includes('"transfer-2"'));
    assert.equal(search.searchParams.get('start'), String(new Date(OUTAGE.restartedAt).getTime() / 1000));
  });

  it('has no submission for a transfer whose "transfer initiated" log is not in Loki yet', async () => {
    const { reading } = read(answers({ submissions: [['transfer-1', 'sub-1']] }));

    const telemetry = await reading;

    assert.equal(telemetry.transfers[1].submission, null);
  });

  it('has no submission for a transfer whose trace Tempo does not hold yet', async () => {
    const { reading } = read(answers({ submissions: [['transfer-1', 'sub-1']] }), (fetchJson) => async (url, options) =>
      url.includes('/api/traces/sub-1') ? { ok: false, status: 404, text: async () => 'trace not found' } : fetchJson(url, options));

    const telemetry = await reading;

    assert.equal(telemetry.transfers[0].submission, null);
  });

  it('does not hide a failure of Tempo other than a missing trace', async () => {
    const { reading } = read(answers({ submissions: [['transfer-1', 'sub-1']] }), (fetchJson) => async (url, options) =>
      url.includes('/api/traces/sub-1') ? { ok: false, status: 500, text: async () => 'broken' } : fetchJson(url, options));

    await assert.rejects(reading, { message: 'Grafana answered 500 to tempo/api/traces/sub-1: broken' });
  });
});
