import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { createRecipientPicker } from './zipf.mjs';

const ACCOUNTS = ['hot', 'a', 'b', 'c'];
const picker = (overrides = {}) => createRecipientPicker({ accounts: ACCOUNTS, hotShare: 0.2, exponent: 1, ...overrides });

describe('createRecipientPicker', () => {
  it('returns the hot account for a draw below the hot share and a cold one from it', () => {
    const pick = picker();

    assert.deepEqual([0, 0.1999].map((draw) => pick(draw, 'x')), ['hot', 'hot']);
    assert.equal(pick(0.2, 'x'), 'a');
  });

  it('shares the cold draws by Zipf weights 1, 1/2 and 1/3 over the cold accounts, in the order of the list', () => {
    const pick = picker();

    assert.deepEqual(
      [0.63, 0.64, 0.85, 0.86, 0.999999].map((draw) => pick(draw, 'x')),
      ['a', 'b', 'b', 'c', 'c'],
    );
  });

  it('returns the hot account for the configured share of an evenly spread set of draws', () => {
    const pick = picker({ hotShare: 0.35 });
    const draws = Array.from({ length: 10000 }, (_, index) => (index + 0.5) / 10000);

    assert.equal(draws.filter((draw) => pick(draw, 'x') === 'hot').length, 3500);
  });

  it('gives the cold accounts the shares of the Zipf weights over an evenly spread set of draws', () => {
    const pick = picker();
    const draws = Array.from({ length: 11000 }, (_, index) => (index + 0.5) / 11000);
    const counts = { hot: 0, a: 0, b: 0, c: 0 };
    draws.forEach((draw) => (counts[pick(draw, 'x')] += 1));

    assert.deepEqual(counts, { hot: 2200, a: 4800, b: 2400, c: 1600 });
  });

  it('flattens the cold shares when the exponent is 0', () => {
    const pick = picker({ exponent: 0 });

    assert.deepEqual([0.3, 0.6, 0.9].map((draw) => pick(draw, 'x')), ['a', 'b', 'c']);
  });

  it('never returns the sender: it moves to the next account of the list, which wraps around', () => {
    const pick = picker();

    assert.equal(pick(0, 'hot'), 'a');
    assert.equal(pick(0.999999, 'c'), 'hot');
    assert.equal(pick(0.3, 'a'), 'b');
  });

  it('is never hot when the hot share is 0', () => {
    assert.equal(picker({ hotShare: 0 })(0, 'x'), 'a');
  });

  for (const [name, options, message] of [
    ['fewer than two accounts', { accounts: ['only'] }, 'a recipient picker needs at least two accounts'],
    ['a hot share of 1', { hotShare: 1 }, 'the hot share must be from 0 included to 1 excluded'],
    ['a negative hot share', { hotShare: -0.1 }, 'the hot share must be from 0 included to 1 excluded'],
    ['a negative exponent', { exponent: -1 }, 'the Zipf exponent must be zero or more'],
  ]) {
    it(`refuses ${name}`, () => {
      assert.throws(() => picker(options), { message });
    });
  }
});
