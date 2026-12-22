import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { generateLoadManifest, parseManifest, passwordVariableName } from './manifest.mjs';

const identity = (overrides = {}) => ({
  id: '00000000-0000-4000-a000-000000000001',
  handle: 'alice',
  displayName: 'Alice Martin',
  currency: 'EUR',
  openingBalance: '12.50',
  login: true,
  ...overrides,
});

const text = (...identities) => JSON.stringify({ identities });

describe('parseManifest', () => {
  it('returns the identities as written', () => {
    const second = identity({ id: '00000000-0000-4000-a000-000000000002', handle: 'bob', login: false });

    assert.deepEqual(parseManifest(text(identity(), second), 'm.json'), [identity(), second]);
  });

  it('refuses text that is not JSON, naming the file', () => {
    assert.throws(() => parseManifest('{', 'm.json'), {
      message: /^manifest m\.json is not valid JSON: /,
    });
  });

  for (const [description, document] of [
    ['a document without an identities list', '{}'],
    ['identities that are not a list', '{"identities": {}}'],
    ['an empty list of identities', text()],
    ['a document that is not an object', '[]'],
  ]) {
    it(`refuses ${description}`, () => {
      assert.throws(() => parseManifest(document, 'm.json'), {
        message: 'manifest m.json: identities must be a list of at least one identity',
      });
    });
  }

  it('refuses a field the manifest does not define', () => {
    assert.throws(() => parseManifest(JSON.stringify({ identities: [identity()], accounts: [] }), 'm.json'), {
      message: 'manifest m.json: accounts is not a field of the manifest',
    });
  });

  it('refuses an identity that is not an object', () => {
    assert.throws(() => parseManifest('{"identities": ["alice"]}', 'm.json'), {
      message: 'manifest m.json, identity 0: an identity must be an object',
    });
  });

  it('refuses a field an identity does not define', () => {
    assert.throws(() => parseManifest(text(identity({ email: 'alice@example.com' })), 'm.json'), {
      message: 'manifest m.json, identity 0: email is not a field of an identity',
    });
  });

  for (const [field, value, reason] of [
    ['id', 'not-a-uuid', 'id must be a UUID'],
    ['handle', '', 'handle must be a non-empty string'],
    ['displayName', 3, 'displayName must be a non-empty string'],
    ['currency', 'euro', 'currency must be three capital letters'],
    ['openingBalance', '-1.00', 'openingBalance must be a decimal string with at most four decimals, zero or more'],
    ['openingBalance', 12, 'openingBalance must be a decimal string with at most four decimals, zero or more'],
    ['openingBalance', '1.23456', 'openingBalance must be a decimal string with at most four decimals, zero or more'],
    ['login', 'yes', 'login must be true or false'],
  ]) {
    it(`refuses an identity whose ${field} is ${JSON.stringify(value)}`, () => {
      assert.throws(() => parseManifest(text(identity({ [field]: value })), 'm.json'), {
        message: `manifest m.json, identity 0: ${reason}`,
      });
    });
  }

  it('refuses a missing field as an invalid one', () => {
    const { login, ...withoutLogin } = identity();

    assert.throws(() => parseManifest(text(withoutLogin), 'm.json'), {
      message: 'manifest m.json, identity 0: login must be true or false',
    });
  });

  it('refuses two identities with the same id', () => {
    assert.throws(() => parseManifest(text(identity(), identity({ handle: 'bob' })), 'm.json'), {
      message: `manifest m.json, identity 1: id ${identity().id} is used twice`,
    });
  });

  it('refuses two identities with the same handle', () => {
    assert.throws(
      () => parseManifest(text(identity(), identity({ id: '00000000-0000-4000-a000-000000000002' })), 'm.json'),
      { message: 'manifest m.json, identity 1: handle alice is used twice' },
    );
  });
});

describe('passwordVariableName', () => {
  it('upper-cases the handle and replaces what a variable name cannot hold', () => {
    assert.equal(passwordVariableName('marco'), 'MARCO_PASSWORD');
    assert.equal(passwordVariableName('load-000042'), 'LOAD_000042_PASSWORD');
  });
});

describe('generateLoadManifest', () => {
  it('numbers the identities from 1, all able to log in, with one id range of their own', () => {
    assert.deepEqual(generateLoadManifest({ count: 2, currency: 'EUR', openingBalance: '2000.00' }), [
      {
        id: '00000000-0000-4000-b000-000000000001',
        handle: 'load-000001',
        displayName: 'Load User 000001',
        currency: 'EUR',
        openingBalance: '2000.00',
        login: true,
      },
      {
        id: '00000000-0000-4000-b000-000000000002',
        handle: 'load-000002',
        displayName: 'Load User 000002',
        currency: 'EUR',
        openingBalance: '2000.00',
        login: true,
      },
    ]);
  });

  it('gives the same manifest on every call', () => {
    const first = generateLoadManifest({ count: 50, currency: 'USD', openingBalance: '1.00' });

    assert.deepEqual(generateLoadManifest({ count: 50, currency: 'USD', openingBalance: '1.00' }), first);
  });

  it('produces a manifest that parseManifest accepts', () => {
    const identities = generateLoadManifest({ count: 30, currency: 'EUR', openingBalance: '5.00' });

    assert.deepEqual(parseManifest(JSON.stringify({ identities }), 'run.json'), identities);
  });

  it('refuses a count below one', () => {
    assert.throws(() => generateLoadManifest({ count: 0, currency: 'EUR', openingBalance: '1.00' }), {
      message: 'the load manifest needs at least one identity',
    });
  });
});
