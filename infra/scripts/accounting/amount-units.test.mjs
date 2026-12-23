import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { formatAmountUnits, parseAmountUnits } from './amount-units.mjs';

describe('parseAmountUnits', () => {
  it('reads a decimal string as a whole number of ten-thousandths', () => {
    assert.equal(parseAmountUnits('2000.0000'), 20000000n);
    assert.equal(parseAmountUnits('0.0001'), 1n);
    assert.equal(parseAmountUnits('2.5'), 25000n);
    assert.equal(parseAmountUnits('7'), 70000n);
    assert.equal(parseAmountUnits('-5.0000'), -50000n);
  });

  it('refuses a text that is not a decimal of at most four fraction digits', () => {
    assert.throws(() => parseAmountUnits('1.00001'), new RangeError('not an amount of at most 4 decimals: 1.00001'));
    assert.throws(() => parseAmountUnits('abc'), new RangeError('not an amount of at most 4 decimals: abc'));
    assert.throws(() => parseAmountUnits(''), new RangeError('not an amount of at most 4 decimals: '));
  });
});

describe('formatAmountUnits', () => {
  it('writes the units back with four fraction digits', () => {
    assert.equal(formatAmountUnits(20000000n), '2000.0000');
    assert.equal(formatAmountUnits(1n), '0.0001');
    assert.equal(formatAmountUnits(0n), '0.0000');
    assert.equal(formatAmountUnits(-50000n), '-5.0000');
    assert.equal(formatAmountUnits(-1n), '-0.0001');
  });
});
