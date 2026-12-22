import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { createTokenCache } from './tokens.mjs';

const SECOND = 1000;

const harness = ({ lifetimeSeconds = 300, marginSeconds = 60, initial = {}, refreshFails = false } = {}) => {
  const clock = { now: 1_000_000 };
  const calls = [];
  let issued = 0;
  const handleOfRefreshToken = new Map(Object.entries(initial).map(([handle, token]) => [token.refreshToken, handle]));
  const tokenOf = (kind, handle) => {
    const number = issued++;
    const refreshToken = `refresh-${handle}-${number}`;
    handleOfRefreshToken.set(refreshToken, handle);
    return {
      accessToken: `${kind}-${handle}-${number}`,
      refreshToken,
      expiresAtMs: clock.now + lifetimeSeconds * SECOND,
    };
  };
  const cache = createTokenCache({
    login: (handle) => {
      calls.push(['login', handle]);
      return tokenOf('login', handle);
    },
    refresh: (refreshToken) => {
      calls.push(['refresh', refreshToken]);
      return refreshFails ? null : tokenOf('refresh', handleOfRefreshToken.get(refreshToken));
    },
    now: () => clock.now,
    marginMs: marginSeconds * SECOND,
    initial,
  });
  return { cache, clock, calls };
};

describe('createTokenCache', () => {
  it('logs an identity in on its first use and reuses the token while it has more than the margin left', () => {
    const { cache, clock, calls } = harness();

    const first = cache.getAccessToken('alice');
    clock.now += 239 * SECOND;

    assert.equal(cache.getAccessToken('alice'), first);
    assert.deepEqual(calls, [['login', 'alice']]);
  });

  it('refreshes the token once no more than the margin is left, with the refresh token it holds', () => {
    const { cache, clock, calls } = harness();
    cache.getAccessToken('alice');
    clock.now += 240 * SECOND;

    assert.equal(cache.getAccessToken('alice'), 'refresh-alice-1');
    assert.deepEqual(calls, [['login', 'alice'], ['refresh', 'refresh-alice-0']]);
  });

  it('logs in again when the refresh is refused', () => {
    const { cache, clock, calls } = harness({ refreshFails: true });
    cache.getAccessToken('alice');
    clock.now += 300 * SECOND;

    assert.equal(cache.getAccessToken('alice'), 'login-alice-1');
    assert.deepEqual(calls.map(([kind]) => kind), ['login', 'refresh', 'login']);
  });

  it('keeps a token per identity', () => {
    const { cache, calls } = harness();

    assert.deepEqual([cache.getAccessToken('alice'), cache.getAccessToken('bob')], ['login-alice-0', 'login-bob-1']);
    assert.deepEqual(calls, [['login', 'alice'], ['login', 'bob']]);
  });

  it('starts from the tokens it is given, refreshing one that is already inside the margin', () => {
    const { cache, clock, calls } = harness({
      initial: {
        alice: { accessToken: 'given-alice', refreshToken: 'given-refresh', expiresAtMs: 1_000_000 + 100 * SECOND },
        bob: { accessToken: 'given-bob', refreshToken: 'given-refresh-bob', expiresAtMs: 1_000_000 + 30 * SECOND },
      },
    });

    assert.equal(cache.getAccessToken('alice'), 'given-alice');
    assert.equal(cache.getAccessToken('bob'), 'refresh-bob-0');
    assert.deepEqual(calls, [['refresh', 'given-refresh-bob']]);
    assert.equal(clock.now, 1_000_000);
  });
});
