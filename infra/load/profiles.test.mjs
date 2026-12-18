import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { PROFILES, getSubmissionCount } from './profiles.mjs';

describe('the functional profile', () => {
  it('runs a fixed number of iterations on a few virtual users, with a duration cap', () => {
    assert.deepEqual(PROFILES.functional, {
      identities: 20,
      scenario: { executor: 'shared-iterations', vus: 5, iterations: 200, maxDuration: '5m' },
    });
  });

  it('counts the iterations as its submissions', () => {
    assert.equal(getSubmissionCount(PROFILES.functional), 200);
  });
});

describe('the reference profile', () => {
  it('holds the lower target of the reference at a constant arrival rate for five minutes', () => {
    assert.deepEqual(PROFILES.reference, {
      identities: 1000,
      scenario: {
        executor: 'constant-arrival-rate',
        rate: 1000,
        timeUnit: '1s',
        duration: '5m',
        preAllocatedVUs: 500,
        maxVUs: 2000,
      },
    });
  });

  it('counts rate times duration as its submissions', () => {
    assert.equal(getSubmissionCount(PROFILES.reference), 300000);
  });
});

describe('getSubmissionCount of a constant arrival rate', () => {
  const countOver = (duration) => getSubmissionCount({ scenario: { executor: 'constant-arrival-rate', rate: 2, duration } });

  it('reads a duration in seconds, minutes or hours', () => {
    assert.deepEqual([countOver('30s'), countOver('5m'), countOver('1h')], [60, 600, 7200]);
  });

  it('refuses a duration it cannot read, rather than computing a wrong count', () => {
    assert.throws(() => countOver('1m30s'), {
      message: 'the duration 1m30s must be a whole number of seconds, minutes or hours: 30s, 5m or 1h',
    });
  });
});
