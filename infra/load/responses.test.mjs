import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { getTransferOutcome, mapTokenResponseToToken } from './responses.mjs';

describe('mapTokenResponseToToken', () => {
  it('keeps both tokens and expires the access token expires_in seconds after the response', () => {
    assert.deepEqual(
      mapTokenResponseToToken({ access_token: 'access', refresh_token: 'refresh', expires_in: 300 }, 1_000_000),
      { accessToken: 'access', refreshToken: 'refresh', expiresAtMs: 1_300_000 },
    );
  });
});

describe('getTransferOutcome', () => {
  const outcomeOf = (status, duplicateOf = null) => getTransferOutcome({ status, duplicateOf });

  it('accepts a 202 only', () => {
    assert.deepEqual(
      [202, 200, 400, 401, 500].map((status) => outcomeOf(status).isAccepted),
      [true, false, false, false, false],
    );
  });

  it('flags a 401 as unauthorized, and nothing else', () => {
    assert.deepEqual(
      [401, 202, 403, 500].map((status) => outcomeOf(status).isUnauthorized),
      [true, false, false, false],
    );
  });

  it('flags a submission that repeats another as a duplicate', () => {
    assert.deepEqual([outcomeOf(202, 12).isDuplicate, outcomeOf(202, 0).isDuplicate, outcomeOf(202).isDuplicate], [true, true, false]);
  });
});
