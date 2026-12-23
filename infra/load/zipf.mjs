const refuse = (message) => {
  throw new RangeError(message);
};

// The first account is the hot one and takes `hotShare` of the draws. The others share the rest
// with Zipf weights 1 / rank^exponent, rank 1 being the first of them.
export const createRecipientPicker = ({ accounts, hotShare, exponent }) => {
  if (accounts.length < 2) {
    refuse('a recipient picker needs at least two accounts');
  }
  if (!(hotShare >= 0 && hotShare < 1)) {
    refuse('the hot share must be from 0 included to 1 excluded');
  }
  if (!(exponent >= 0)) {
    refuse('the Zipf exponent must be zero or more');
  }
  const weights = accounts.slice(1).map((_, position) => (position + 1) ** -exponent);
  const total = weights.reduce((sum, weight) => sum + weight, 0);
  let cumulative = 0;
  const coldBounds = weights.map((weight) => {
    cumulative += weight / total;
    return cumulative;
  });

  const pickIndex = (draw) => {
    if (draw < hotShare) {
      return 0;
    }
    const coldDraw = (draw - hotShare) / (1 - hotShare);
    const position = coldBounds.findIndex((bound) => coldDraw < bound);
    return 1 + (position === -1 ? coldBounds.length - 1 : position);
  };

  return (draw, senderId) => {
    const index = pickIndex(draw);
    return accounts[index] === senderId ? accounts[(index + 1) % accounts.length] : accounts[index];
  };
};
