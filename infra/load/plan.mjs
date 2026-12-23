import { createRandom } from './random.mjs';
import { createRecipientPicker } from './zipf.mjs';

const HEX_RADIX = 16;
const UINT32_RANGE = 2 ** 32;
const UUID_VERSION_4_MASK = 0x4000;
const UUID_VARIANT_MASK = 0x8000;

const toHex = (value, width) => value.toString(HEX_RADIX).padStart(width, '0');

const drawIdempotencyKey = (random) => {
  const word = () => Math.floor(random() * UINT32_RANGE);
  const [first, second, third, fourth] = [word(), word(), word(), word()];
  return [
    toHex(first, 8),
    toHex(second >>> 16, 4),
    toHex(((second & 0x0fff) | UUID_VERSION_4_MASK) >>> 0, 4),
    toHex(((third >>> 16) & 0x3fff) | UUID_VARIANT_MASK, 4),
    `${toHex(third & 0xffff, 4)}${toHex(fourth, 8)}`,
  ].join('-');
};

// The plan of submission `index` depends on the seed and the index alone, never on what the virtual
// users did before: two runs with one seed send the same transfers.
export const createSubmissionPlanner = ({ seed, accounts, hotShare, exponent, duplicateShare, currency, amounts }) => {
  const pickRecipient = createRecipientPicker({ accounts, hotShare, exponent });

  const isDuplicateAt = (index) => index > 0 && createRandom(seed, index)() < duplicateShare;

  const planOriginalAt = (index) => {
    const random = createRandom(seed, index);
    random();
    const senderId = accounts[Math.floor(random() * accounts.length)];
    const recipientId = pickRecipient(random(), senderId);
    const amount = amounts[Math.floor(random() * amounts.length)];
    return {
      index,
      senderId,
      recipientId,
      amount: { currency, amount },
      idempotencyKey: drawIdempotencyKey(random),
      duplicateOf: null,
    };
  };

  const planAt = (index) => {
    let originalIndex = index;
    while (isDuplicateAt(originalIndex)) {
      originalIndex -= 1;
    }
    const original = planOriginalAt(originalIndex);
    return originalIndex === index ? original : { ...original, index, duplicateOf: originalIndex };
  };

  return { planAt };
};
