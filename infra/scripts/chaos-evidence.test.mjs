import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { computePerformance, describeMachine } from './chaos-evidence.mjs';

const at = (seconds) => new Date(Date.UTC(2026, 0, 1, 10, 0, seconds));

const SUMMARY = {
  metrics: {
    transfers_accepted: { values: { count: 200 } },
    http_req_duration: { values: { avg: 12.345, 'p(95)': 40.5, max: 99.04 } },
  },
};

const MEASURES = {
  summary: SUMMARY,
  workloadStartedAt: at(0),
  workloadEndedAt: at(10),
  settledAt: at(40),
  completedTransfers: 150,
  postings: 300,
};

describe('computePerformance', () => {
  it('gives the accepted, completed and posting rates, the latency and the durations', () => {
    assert.deepEqual(computePerformance(MEASURES), {
      workloadSeconds: 10,
      settledAfterSeconds: 40,
      transfersAccepted: 200,
      acceptedPerSecond: 20,
      transfersCompleted: 150,
      completedPerSecond: 3.75,
      postings: 300,
      postingsPerSecond: 7.5,
      latencyMs: { average: 12.35, p95: 40.5, max: 99.04 },
      consumerLag: null,
    });
  });

  it('reads the metrics of a summary that has no values level', () => {
    const summary = { metrics: { transfers_accepted: { count: 5 }, http_req_duration: { avg: 1, 'p(95)': 2, max: 3 } } };

    const performance = computePerformance({ ...MEASURES, summary });

    assert.deepEqual([performance.transfersAccepted, performance.latencyMs], [5, { average: 1, p95: 2, max: 3 }]);
  });

  it('has no latency when the summary has none, and no accepted transfer when no counter was written', () => {
    const performance = computePerformance({ ...MEASURES, summary: { metrics: {} } });

    assert.deepEqual([performance.transfersAccepted, performance.acceptedPerSecond, performance.latencyMs], [0, 0, null]);
  });

  it('has no rate when no time passed', () => {
    const performance = computePerformance({ ...MEASURES, workloadEndedAt: at(0), settledAt: at(0) });

    assert.deepEqual(
      [performance.acceptedPerSecond, performance.completedPerSecond, performance.postingsPerSecond],
      [null, null, null],
    );
  });
});

describe('describeMachine', () => {
  it('names the system, the processor, the memory and the tools of the run', () => {
    const os = {
      platform: () => 'linux',
      release: () => '7.0.0',
      arch: () => 'x64',
      cpus: () => [{ model: 'Fast CPU' }, { model: 'Fast CPU' }],
      totalmem: () => 8589934592,
    };

    assert.deepEqual(describeMachine({ os, nodeVersion: 'v24.0.0', k6Image: 'grafana/k6:2.4.0' }), {
      platform: 'linux',
      release: '7.0.0',
      arch: 'x64',
      cpuModel: 'Fast CPU',
      cpuCount: 2,
      memoryBytes: 8589934592,
      nodeVersion: 'v24.0.0',
      k6Image: 'grafana/k6:2.4.0',
    });
  });
});
