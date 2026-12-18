const UUID_PATTERN = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
const CURRENCY_PATTERN = /^[A-Z]{3}$/;
const BALANCE_PATTERN = /^\d+(\.\d{1,4})?$/;

const LOAD_ID_PREFIX = '00000000-0000-4000-b000-';
const LOAD_NUMBER_WIDTH = 6;
const LOAD_ID_NUMBER_WIDTH = 12;

const isNonEmptyString = (value) => typeof value === 'string' && value.length > 0;

const FIELD_RULES = [
  ['id', (value) => typeof value === 'string' && UUID_PATTERN.test(value), 'id must be a UUID'],
  ['handle', isNonEmptyString, 'handle must be a non-empty string'],
  ['displayName', isNonEmptyString, 'displayName must be a non-empty string'],
  ['currency', (value) => typeof value === 'string' && CURRENCY_PATTERN.test(value), 'currency must be three capital letters'],
  [
    'openingBalance',
    (value) => typeof value === 'string' && BALANCE_PATTERN.test(value),
    'openingBalance must be a decimal string with at most four decimals, zero or more',
  ],
  ['login', (value) => typeof value === 'boolean', 'login must be true or false'],
];

export class ManifestError extends Error {}

const refuse = (path, position, reason) => {
  throw new ManifestError(`manifest ${path}, identity ${position}: ${reason}`);
};

export const parseManifest = (text, path) => {
  let document;
  try {
    document = JSON.parse(text);
  } catch (error) {
    throw new ManifestError(`manifest ${path} is not valid JSON: ${error.message}`);
  }
  if (document === null || !Array.isArray(document.identities)) {
    throw new ManifestError(`manifest ${path} must hold an "identities" list`);
  }
  if (document.identities.length === 0) {
    throw new ManifestError(`manifest ${path} must hold at least one identity`);
  }
  const ids = new Set();
  const handles = new Set();
  return document.identities.map((raw, position) => {
    for (const [field, isValid, reason] of FIELD_RULES) {
      if (!isValid(raw?.[field])) {
        refuse(path, position, reason);
      }
    }
    if (ids.has(raw.id)) {
      refuse(path, position, `id ${raw.id} is used twice`);
    }
    if (handles.has(raw.handle)) {
      refuse(path, position, `handle ${raw.handle} is used twice`);
    }
    ids.add(raw.id);
    handles.add(raw.handle);
    const { id, handle, displayName, currency, openingBalance, login } = raw;
    return { id, handle, displayName, currency, openingBalance, login };
  });
};

export const passwordVariableName = (handle) => `${handle.toUpperCase().replace(/[^A-Z0-9]/g, '_')}_PASSWORD`;

export const generateLoadManifest = ({ count, currency, openingBalance }) => {
  if (count < 1) {
    throw new ManifestError('the load manifest needs at least one identity');
  }
  return Array.from({ length: count }, (_, index) => {
    const number = index + 1;
    return {
      id: `${LOAD_ID_PREFIX}${String(number).padStart(LOAD_ID_NUMBER_WIDTH, '0')}`,
      handle: `load-${String(number).padStart(LOAD_NUMBER_WIDTH, '0')}`,
      displayName: `Load User ${String(number).padStart(LOAD_NUMBER_WIDTH, '0')}`,
      currency,
      openingBalance,
      login: true,
    };
  });
};
