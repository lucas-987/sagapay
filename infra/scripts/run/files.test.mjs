import assert from 'node:assert/strict';
import { X509Certificate } from 'node:crypto';
import { mkdtempSync, readFileSync, readdirSync, statSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { describe, it } from 'node:test';
import { parseManifest } from '../seed/manifest.mjs';
import { parsePasswordEnvironment } from '../seed/realm.mjs';
import { getProjectName, prepareRunFiles } from './files.mjs';

const BASE_REALM = { realm: 'sagapay', users: [], clients: [{ clientId: 'sagapay-cli' }] };

const prepare = (overrides = {}) => {
  const runDirectory = mkdtempSync(join(tmpdir(), 'run-'));
  let counter = 0;
  const run = prepareRunFiles({
    profileName: 'functional',
    seed: 7,
    runDirectory,
    repositoryRoot: '/repository',
    baseRealm: BASE_REALM,
    ports: { gateway: 18080, keycloak: 18180 },
    createPassword: () => `password-${(counter += 1)}`,
    ...overrides,
  });
  return { run, runDirectory };
};

const readJson = (directory, file) => JSON.parse(readFileSync(join(directory, file), 'utf8'));

describe('prepareRunFiles', () => {
  it('writes a manifest of the profile\'s identities, each with the opening funds of the whole workload', () => {
    const { runDirectory } = prepare();

    const identities = parseManifest(readFileSync(join(runDirectory, 'manifest.json'), 'utf8'), 'manifest.json');

    assert.equal(identities.length, 20);
    assert.deepEqual(
      [...new Set(identities.map(({ currency, openingBalance, login }) => `${currency} ${openingBalance} ${login}`))],
      ['EUR 2000.00 true'],
    );
  });

  it('writes a realm whose users have the ids of the manifest', () => {
    const { runDirectory } = prepare();

    const realm = readJson(runDirectory, 'realm/sagapay-realm.json');
    const manifest = readJson(runDirectory, 'manifest.json');

    assert.deepEqual(
      realm.users.map((user) => user.id),
      manifest.identities.map((identity) => identity.id),
    );
    assert.deepEqual(realm.clients, BASE_REALM.clients);
  });

  it('writes one password per identity into the environment file, and none into the realm or the manifest', () => {
    const { runDirectory } = prepare();

    const identities = parseManifest(readFileSync(join(runDirectory, 'manifest.json'), 'utf8'), 'manifest.json');
    const passwords = parsePasswordEnvironment(readFileSync(join(runDirectory, 'keycloak.env'), 'utf8'), identities);

    // The twelve passwords of the stack are drawn first, then one for each identity in manifest order.
    assert.deepEqual(
      passwords,
      Object.fromEntries(Array.from({ length: 20 }, (_, index) => [`load-${String(index + 1).padStart(6, '0')}`, `password-${index + 13}`])),
    );
    for (const file of ['manifest.json', 'realm/sagapay-realm.json']) {
      assert.ok(Object.values(passwords).every((password) => !readFileSync(join(runDirectory, file), 'utf8').includes(password)));
    }
  });

  it('writes the secrets of the isolated stack into its own environment file', () => {
    const { runDirectory } = prepare();

    assert.equal(
      readFileSync(join(runDirectory, 'compose.env'), 'utf8'),
      [
        'LEDGER_DB_PASSWORD=password-1',
        'ORCHESTRATOR_DB_PASSWORD=password-2',
        'FRAUD_DB_PASSWORD=password-3',
        'APICURIO_DB_PASSWORD=password-4',
        'LEDGER_APP_PASSWORD=password-5',
        'ORCHESTRATOR_APP_PASSWORD=password-6',
        'FRAUD_APP_PASSWORD=password-7',
        'FRAUD_CONNECTOR_PASSWORD=password-8',
        'ORCHESTRATOR_CONNECTOR_PASSWORD=password-9',
        'SCRAPER_PASSWORD=password-10',
        'KEYCLOAK_ADMIN_PASSWORD=password-11',
        'ORCHESTRATOR_CLIENT_ID=transfer-orchestrator',
        'SAGAPAY_FRAUD_VERIFICATION_CODE=password-12',
        '',
      ].join('\n'),
    );
  });

  it('gives the Grafana admin account and the outbox monitoring roles passwords of their own when the stack runs the observability profile', () => {
    const { runDirectory } = prepare({ observability: true });

    assert.deepEqual(
      readFileSync(join(runDirectory, 'compose.env'), 'utf8').split('\n').slice(-4),
      ['GRAFANA_ADMIN_PASSWORD=password-13', 'ORCHESTRATOR_OUTBOX_MONITOR_PASSWORD=password-14', 'FRAUD_OUTBOX_MONITOR_PASSWORD=password-15', ''],
    );
  });

  it('gives no password of the observability profile to a stack without it', () => {
    const { runDirectory } = prepare();

    assert.doesNotMatch(readFileSync(join(runDirectory, 'compose.env'), 'utf8'), /GRAFANA|OUTBOX_MONITOR/);
  });

  it('lets only the owner enter the run directory, and Keycloak\'s user read the file it mounts', () => {
    const runDirectory = join(mkdtempSync(join(tmpdir(), 'run-')), 'new', 'run');
    // The strictest umask: what a container has to read does not depend on it.
    const umask = process.umask(0o077);
    try {
      prepareRunFiles({
        profileName: 'functional',
        seed: 7,
        runDirectory,
        repositoryRoot: '/repository',
        baseRealm: BASE_REALM,
        ports: { gateway: 18080, keycloak: 18180 },
        createPassword: () => 'secret',
      });
    } finally {
      process.umask(umask);
    }

    assert.deepEqual(
      [runDirectory, join(runDirectory, 'keycloak.env'), join(runDirectory, 'compose.env')].map((path) => statSync(path).mode & 0o777),
      [0o700, 0o644, 0o600],
    );
  });

  it('describes the run in its settings, with the addresses of the isolated project', () => {
    const { run, runDirectory } = prepare();

    assert.deepEqual(readJson(runDirectory, 'settings.json'), run.settings);
    assert.deepEqual(run.settings, {
      profile: 'functional',
      seed: 7,
      identities: 20,
      currency: 'EUR',
      amounts: ['1.00', '2.50', '5.00', '10.00'],
      hotShare: 0.2,
      exponent: 1.1,
      duplicateShare: 0.05,
      tokenMarginSeconds: 60,
      clientId: 'sagapay-cli',
      scenario: { executor: 'shared-iterations', vus: 5, iterations: 200, maxDuration: '5m' },
      gatewayUrl: 'http://localhost:18080',
      tokenUrl: 'http://localhost:18180/realms/sagapay/protocol/openid-connect/token',
    });
  });

  it('issues the certificates of the isolated stack in the run directory', () => {
    const { runDirectory } = prepare();

    const certificate = new X509Certificate(readFileSync(join(runDirectory, 'certs/keycloak/tls.crt')));
    const authority = new X509Certificate(readFileSync(join(runDirectory, 'certs/ca/ca.crt')));

    assert.equal(certificate.subjectAltName, 'DNS:keycloak');
    assert.equal(certificate.verify(authority.publicKey), true);
  });

  it('gives the project the name of the run directory and its files', () => {
    const { run, runDirectory } = prepare();
    const name = runDirectory.slice(runDirectory.lastIndexOf('/') + 1);

    assert.deepEqual(run, {
      ...run,
      project: `sagapay-load-${name.toLowerCase()}`,
      files: {
        manifest: join(runDirectory, 'manifest.json'),
        realmDirectory: join(runDirectory, 'realm'),
        keycloakEnvironment: join(runDirectory, 'keycloak.env'),
        certificatesDirectory: join(runDirectory, 'certs'),
        composeEnvironment: join(runDirectory, 'compose.env'),
        settings: join(runDirectory, 'settings.json'),
        snapshot: join(runDirectory, 'snapshot.json'),
      },
    });
    assert.deepEqual(readdirSync(runDirectory).sort(), ['certs', 'compose.env', 'keycloak.env', 'manifest.json', 'realm', 'settings.json']);
  });

  it('refuses a run directory inside the repository, whose tracked files must stay clean', () => {
    assert.throws(() => prepare({ runDirectory: '/repository/infra/runs/one' }), {
      message: 'the run directory /repository/infra/runs/one is inside the repository /repository: choose one outside it',
    });
  });

  it('refuses a profile it does not know', () => {
    assert.throws(() => prepare({ profileName: 'huge' }), {
      message: 'unknown profile huge: use functional or reference',
    });
  });
});

describe('getProjectName', () => {
  it('lowercases the name of the run directory and replaces what a Compose project cannot hold', () => {
    assert.equal(getProjectName('/tmp/Run 1.A_b-c'), 'sagapay-load-run-1-a_b-c');
  });
});
