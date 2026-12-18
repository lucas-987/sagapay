import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { createRandom } from './random.mjs';

const draw = (random, count) => Array.from({ length: count }, () => random());

describe('createRandom', () => {
  it('gives the same draws for the same seed and index', () => {
    assert.deepEqual(draw(createRandom(7, 3), 5), draw(createRandom(7, 3), 5));
  });

  it('gives other draws for another seed or another index', () => {
    const reference = draw(createRandom(7, 3), 5);

    assert.notDeepEqual(draw(createRandom(8, 3), 5), reference);
    assert.notDeepEqual(draw(createRandom(7, 4), 5), reference);
  });

  it('draws numbers from 0 included to 1 excluded', () => {
    const draws = Array.from({ length: 2000 }, (_, index) => createRandom(1, index)());

    assert.ok(draws.every((value) => value >= 0 && value < 1));
  });

  it('keeps its draws from one release to the next, which a repeatable run depends on', () => {
    assert.deepEqual(draw(createRandom(42, 0), 3), PINNED_DRAWS);
  });
});

const PINNED_DRAWS = [0.7985025211237371, 0.6608658691402525, 0.09287099540233612];
