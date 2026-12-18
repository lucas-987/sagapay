const FRACTION_DIGITS = 4;
const UNITS_PER_WHOLE = 10n ** BigInt(FRACTION_DIGITS);
const AMOUNT_PATTERN = new RegExp(`^(-?)(\\d+)(?:\\.(\\d{1,${FRACTION_DIGITS}}))?$`);

export const parseAmountUnits = (text) => {
  const match = AMOUNT_PATTERN.exec(text);
  if (match === null) {
    throw new RangeError(`not an amount of at most ${FRACTION_DIGITS} decimals: ${text}`);
  }
  const [, sign, whole, fraction = ''] = match;
  const units = BigInt(whole) * UNITS_PER_WHOLE + BigInt(fraction.padEnd(FRACTION_DIGITS, '0'));
  return sign === '-' ? -units : units;
};

export const formatAmountUnits = (units) => {
  const sign = units < 0n ? '-' : '';
  const absolute = units < 0n ? -units : units;
  const fraction = String(absolute % UNITS_PER_WHOLE).padStart(FRACTION_DIGITS, '0');
  return `${sign}${absolute / UNITS_PER_WHOLE}.${fraction}`;
};
