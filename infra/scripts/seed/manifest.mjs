import Ajv2020 from 'ajv/dist/2020.js';
// The ledger reads the same schema when it seeds, so a manifest both accept is one contract. It is
// imported rather than read from disk because the k6 workload checks its manifest with this module.
import SCHEMA from '../../../ledger-accounts-service/src/main/resources/seed/manifest.schema.json' with { type: 'json' };

const IDENTITY_SCHEMA = SCHEMA.$defs.identity;
const validate = new Ajv2020().compile(SCHEMA);

const LOAD_ID_PREFIX = '00000000-0000-4000-b000-';
const LOAD_NUMBER_WIDTH = 6;
const LOAD_ID_NUMBER_WIDTH = 12;

export class ManifestError extends Error {}

const refuse = (path, position, reason) => {
  throw new ManifestError(`manifest ${path}, identity ${position}: ${reason}`);
};

// The reason of a refusal is the description the schema gives the property at fault.
const reasonOf = ({ instancePath, keyword, params }) => {
  // A JSON pointer: '', '/identities', '/identities/<n>' or '/identities/<n>/<field>'.
  const [, index, field] = instancePath.split('/').slice(1);
  if (index === undefined) {
    return {
      reason:
        keyword === 'additionalProperties'
          ? `${params.additionalProperty} is not a field of the manifest`
          : SCHEMA.properties.identities.description,
    };
  }
  const position = Number(index);
  if (field !== undefined) {
    return { position, reason: IDENTITY_SCHEMA.properties[field].description };
  }
  if (keyword === 'additionalProperties') {
    return { position, reason: `${params.additionalProperty} is not a field of an identity` };
  }
  if (keyword === 'required') {
    return { position, reason: IDENTITY_SCHEMA.properties[params.missingProperty].description };
  }
  return { position, reason: IDENTITY_SCHEMA.description };
};

export const parseManifest = (text, path) => {
  let document;
  try {
    document = JSON.parse(text);
  } catch (error) {
    throw new ManifestError(`manifest ${path} is not valid JSON: ${error.message}`);
  }
  if (!validate(document)) {
    const { position, reason } = reasonOf(validate.errors[0]);
    if (position === undefined) {
      throw new ManifestError(`manifest ${path}: ${reason}`);
    }
    refuse(path, position, reason);
  }
  const ids = new Set();
  const handles = new Set();
  document.identities.forEach(({ id, handle }, position) => {
    if (ids.has(id)) {
      refuse(path, position, `id ${id} is used twice`);
    }
    if (handles.has(handle)) {
      refuse(path, position, `handle ${handle} is used twice`);
    }
    ids.add(id);
    handles.add(handle);
  });
  return document.identities;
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
