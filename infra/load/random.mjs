const UINT32_RANGE = 2 ** 32;
const SEED_MIX = 0x9e3779b9;
const INDEX_MIX = 0x85ebca6b;
const STATE_STEP = 0x6d2b79f5;

const mixSeedAndIndex = (seed, index) => {
  let state = Math.imul((seed ^ SEED_MIX) >>> 0, INDEX_MIX) ^ index;
  state = Math.imul(state ^ (state >>> 16), INDEX_MIX);
  return (state ^ (state >>> 13)) >>> 0;
};

// Mulberry32 over a state mixed from the seed and the index: the draws of one submission depend on
// nothing else, so a run plans it the same whichever virtual user takes it.
export const createRandom = (seed, index) => {
  let state = mixSeedAndIndex(seed, index);
  return () => {
    state = (state + STATE_STEP) >>> 0;
    let mixed = Math.imul(state ^ (state >>> 15), state | 1);
    mixed ^= mixed + Math.imul(mixed ^ (mixed >>> 7), mixed | 61);
    return ((mixed ^ (mixed >>> 14)) >>> 0) / UINT32_RANGE;
  };
};
