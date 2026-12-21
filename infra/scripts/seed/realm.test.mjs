import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { mkdtempSync, readFileSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { describe, it } from 'node:test';
import { fileURLToPath } from 'node:url';
import { parseManifest } from './manifest.mjs';
import { generateRealm, parsePasswordEnvironment, renderPasswordEnvironment } from './realm.mjs';

const infra = (relative) => fileURLToPath(new URL(`../../${relative}`, import.meta.url));

const identity = (overrides = {}) => ({
  id: '00000000-0000-4000-a000-000000000001',
  handle: 'alice',
  displayName: 'Alice Martin',
  currency: 'EUR',
  openingBalance: '0.00',
  login: true,
  ...overrides,
});

const base = { realm: 'sagapay', users: [], clients: [{ clientId: 'sagapay-cli' }] };

describe('generateRealm', () => {
  it('gives an identity that logs in a user with its account id and a password variable', () => {
    assert.deepEqual(generateRealm(base, [identity()]), {
      realm: 'sagapay',
      users: [
        {
          id: '00000000-0000-4000-a000-000000000001',
          username: 'alice',
          enabled: true,
          emailVerified: true,
          firstName: 'Alice',
          lastName: 'Martin',
          email: 'alice@sagapay.local',
          credentials: [{ type: 'password', value: '${ALICE_PASSWORD}', temporary: false }],
        },
      ],
      clients: [{ clientId: 'sagapay-cli' }],
    });
  });

  it('gives an identity that does not log in no user', () => {
    const realm = generateRealm(base, [identity({ login: false }), identity({ id: '00000000-0000-4000-a000-000000000002', handle: 'bob' })]);

    assert.deepEqual(
      realm.users.map((user) => [user.id, user.username]),
      [['00000000-0000-4000-a000-000000000002', 'bob']],
    );
  });

  it('keeps the last words of a display name together as the last name', () => {
    const [user] = generateRealm(base, [identity({ displayName: 'Ana Maria de Souza' })]).users;

    assert.deepEqual([user.firstName, user.lastName], ['Ana', 'Maria de Souza']);
  });

  it('gives a one-word display name a first name only', () => {
    const [user] = generateRealm(base, [identity({ displayName: 'Madonna' })]).users;

    assert.deepEqual([user.firstName, 'lastName' in user], ['Madonna', false]);
  });

  it('leaves the rest of the realm as written', () => {
    const realm = generateRealm({ ...base, sslRequired: 'none' }, []);

    assert.deepEqual(realm, { realm: 'sagapay', users: [], clients: [{ clientId: 'sagapay-cli' }], sslRequired: 'none' });
  });

  it('refuses a base that already lists users, which the script would overwrite', () => {
    assert.throws(() => generateRealm({ ...base, users: [{ username: 'x' }] }, []), {
      message: 'the base realm must hold an empty "users" list: its users come from the manifest',
    });
  });
});

describe('renderPasswordEnvironment', () => {
  it('lists the password variable of each identity that logs in, with the value the caller gives', () => {
    const identities = [identity(), identity({ id: '00000000-0000-4000-a000-000000000002', handle: 'bob', login: false }), identity({ id: '00000000-0000-4000-a000-000000000003', handle: 'load-3' })];

    assert.equal(renderPasswordEnvironment(identities, (handle) => `pw-${handle}`), 'ALICE_PASSWORD=pw-alice\nLOAD_3_PASSWORD=pw-load-3\n');
  });
});

describe('parsePasswordEnvironment', () => {
  it('reads each variable of a rendered environment into a password by handle', () => {
    const identities = [identity(), identity({ id: '00000000-0000-4000-a000-000000000003', handle: 'load-3' })];
    const text = renderPasswordEnvironment(identities, (handle) => `p=${handle}==`);

    assert.deepEqual(parsePasswordEnvironment(text, identities), { alice: 'p=alice==', 'load-3': 'p=load-3==' });
  });

  it('refuses an environment without the variable of an identity that logs in', () => {
    assert.throws(() => parsePasswordEnvironment('OTHER=1\n', [identity()]), {
      message: 'the password environment holds no ALICE_PASSWORD',
    });
  });
});

describe('the realm file of the repository', () => {
  const sampleManifest = () => parseManifest(readFileSync(infra('seed/sample-manifest.json'), 'utf8'), 'sample-manifest.json');

  it('is the one generated from the sample manifest', () => {
    const base = JSON.parse(readFileSync(infra('seed/sagapay-realm.base.json'), 'utf8'));
    const expected = `${JSON.stringify(generateRealm(base, sampleManifest()), null, 2)}\n`;

    assert.equal(readFileSync(infra('keycloak/sagapay-realm.json'), 'utf8'), expected);
  });

  it('gets its passwords from the variables the example env file declares', () => {
    const declared = readFileSync(infra('keycloak.env.example'), 'utf8')
      .split('\n')
      .filter((line) => line.includes('=') && !line.startsWith('#'))
      .map((line) => line.slice(0, line.indexOf('=')));

    assert.deepEqual(declared, renderPasswordEnvironment(sampleManifest(), () => '').trim().split('\n').map((line) => line.slice(0, -1)));
  });
});

describe('generate-realm.mjs', () => {
  it('writes the realm generated from the manifest and the base it is given', () => {
    const directory = mkdtempSync(join(tmpdir(), 'realm-'));
    writeFileSync(join(directory, 'manifest.json'), JSON.stringify({ identities: [identity()] }));
    writeFileSync(join(directory, 'base.json'), JSON.stringify(base));

    execFileSync('node', [
      infra('scripts/seed/generate-realm.mjs'),
      '--manifest', join(directory, 'manifest.json'),
      '--base', join(directory, 'base.json'),
      '--out', join(directory, 'realm.json'),
    ]);

    assert.equal(
      readFileSync(join(directory, 'realm.json'), 'utf8'),
      `${JSON.stringify(generateRealm(base, [identity()]), null, 2)}\n`,
    );
  });

  it('stops with the reason on stderr and exit code 1 when the manifest is refused', () => {
    const directory = mkdtempSync(join(tmpdir(), 'realm-'));
    writeFileSync(join(directory, 'manifest.json'), '{}');
    writeFileSync(join(directory, 'base.json'), JSON.stringify(base));

    assert.throws(
      () =>
        execFileSync('node', [
          infra('scripts/seed/generate-realm.mjs'),
          '--manifest', join(directory, 'manifest.json'),
          '--base', join(directory, 'base.json'),
          '--out', join(directory, 'realm.json'),
        ], { stdio: 'pipe' }),
      (error) => error.status === 1 && error.stderr.toString() === `manifest ${join(directory, 'manifest.json')}: identities must be a list of at least one identity\n`,
    );
  });
});
