import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { createHash, randomBytes } from 'node:crypto';
import { chmodSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import https from 'node:https';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { after, before, beforeEach, describe, it } from 'node:test';
import { fileURLToPath } from 'node:url';
import { generateLoadManifest, parseManifest } from './manifest.mjs';
import { generateRealm, renderPasswordEnvironment } from './realm.mjs';

const infra = (file) => fileURLToPath(new URL(`../../${file}`, import.meta.url));
const readJson = (file) => JSON.parse(readFileSync(infra(file), 'utf8'));

const START_TIMEOUT_SECONDS = 240;
const PASSWORD = 'test-password';
const WRONG_PASSWORD = 'wrong-password';
const ADMIN_PASSWORD = 'test-admin-password';
const LOCK_SECONDS = 30 * 60;
const REFUSED = { status: 400, body: { error: 'invalid_grant', error_description: 'Invalid user credentials' } };

const sampleRealm = () => ({
  name: 'sample',
  identities: parseManifest(readFileSync(infra('seed/sample-manifest.json'), 'utf8'), 'sample-manifest.json'),
  realmDirectory: infra('keycloak'),
});

// What a load run imports: the same base, with its synthetic identities.
const generatedRealm = (scratch) => {
  const identities = generateLoadManifest({ count: 3, currency: 'EUR', openingBalance: '0.00' });
  const realmDirectory = mkdtempSync(join(scratch, 'realm-'));
  chmodSync(realmDirectory, 0o755);
  writeFileSync(join(realmDirectory, 'sagapay-realm.json'), JSON.stringify(generateRealm(readJson('seed/sagapay-realm.base.json'), identities)));
  return { name: 'load', identities, realmDirectory };
};

const startKeycloak = (scratch, { name, identities, realmDirectory }) => {
  const certificates = join(scratch, 'certs');
  const override = join(scratch, 'override.yml');
  const keycloakEnvironment = join(scratch, 'keycloak.env');
  execFileSync('sh', [infra('scripts/certs/generate-certificates.sh'), certificates], { stdio: 'pipe' });
  // Loopback ports of the test's own, so that it runs beside a local stack.
  writeFileSync(override, 'services:\n  keycloak:\n    ports: !override\n      - "127.0.0.1::8180"\n      - "127.0.0.1::8443"\n');
  writeFileSync(keycloakEnvironment, renderPasswordEnvironment(identities, () => PASSWORD));
  const environment = {
    ...process.env,
    SAGAPAY_CERTS_DIR: certificates,
    KEYCLOAK_ENV_FILE: keycloakEnvironment,
    KEYCLOAK_REALM_DIR: realmDirectory,
    SCRAPER_PASSWORD: 'test-scraper-password',
    KEYCLOAK_ADMIN_PASSWORD: ADMIN_PASSWORD,
  };
  const project = `${process.env.COMPOSE_PROJECT_NAME ?? 'sagapay'}-lockout-${name}-${process.pid}`;
  const compose = (...args) =>
    execFileSync('docker', ['compose', '-p', project, '-f', infra('docker-compose.yml'), '-f', override, ...args], {
      env: environment,
      encoding: 'utf8',
      stdio: 'pipe',
    });
  const getPublishedPort = (port) => Number(compose('port', 'keycloak', String(port)).trim().split(':').at(-1));
  const stop = () => compose('down', '--volumes', '--remove-orphans');
  try {
    compose('up', '--detach', '--wait', '--wait-timeout', String(START_TIMEOUT_SECONDS), 'keycloak');
  } catch (error) {
    stop();
    throw error;
  }
  return { url: `http://127.0.0.1:${getPublishedPort(8180)}`, tlsPort: getPublishedPort(8443), certificates, stop };
};

const describeLockout = (title, createRealm) => {
  describe(title, () => {
    let scratch;
    let keycloak;
    let user;
    let otherUser;

    const requestToken = async (realm, form) => {
      const response = await fetch(`${keycloak.url}/realms/${realm}/protocol/openid-connect/token`, {
        method: 'POST',
        body: new URLSearchParams(form),
      });
      return { status: response.status, body: await response.json() };
    };
    const login = (identity, password) =>
      requestToken('sagapay', { grant_type: 'password', client_id: 'sagapay-cli', username: identity.handle, password });
    const failLogins = async (identity, count) => {
      for (let attempt = 0; attempt < count; attempt += 1) {
        assert.deepEqual(await login(identity, WRONG_PASSWORD), REFUSED);
      }
    };
    const callAdmin = async (path, method = 'GET') => {
      const { body } = await requestToken('master', {
        grant_type: 'password',
        client_id: 'admin-cli',
        username: 'admin',
        password: ADMIN_PASSWORD,
      });
      const response = await fetch(`${keycloak.url}/admin/realms/sagapay${path}`, {
        method,
        headers: { authorization: `Bearer ${body.access_token}` },
      });
      assert.equal(response.ok, true, `${method} ${path} answered ${response.status}`);
      const text = await response.text();
      return text === '' ? undefined : JSON.parse(text);
    };
    const getFailures = (identity) => callAdmin(`/attack-detection/brute-force/users/${identity.id}`);

    // The login page a browser gets for the frontend, filled in and sent. Returns what the answer shows.
    const signInOnLoginPage = async (identity, password) => {
      const query = new URLSearchParams({
        client_id: 'sagapay-frontend',
        response_type: 'code',
        scope: 'openid',
        redirect_uri: 'http://localhost:8088/auth/callback',
        code_challenge: createHash('sha256').update(randomBytes(32)).digest('base64url'),
        code_challenge_method: 'S256',
      });
      const page = await fetch(`${keycloak.url}/realms/sagapay/protocol/openid-connect/auth?${query}`);
      const action = new URL(/id="kc-form-login"[^>]*action="([^"]+)"/.exec(await page.text())[1].replaceAll('&amp;', '&'));
      const answer = await fetch(`${keycloak.url}${action.pathname}${action.search}`, {
        method: 'POST',
        redirect: 'manual',
        headers: { cookie: page.headers.getSetCookie().map((cookie) => cookie.split(';')[0]).join('; ') },
        body: new URLSearchParams({ username: identity.handle, password }),
      });
      const html = await answer.text();
      // The values that differ on every page are the only ones taken out of the comparison.
      const shown = html
        .replaceAll(/(session_code|execution|tab_id|client_data)=[^&"']+/g, '$1=')
        .replaceAll(/nonce="[^"]*"/g, 'nonce=""')
        .replaceAll(/(checkAuthSession|startSessionPolling)\([^)]*\)/gs, '$1()')
        .replaceAll(/"[A-Za-z0-9_\/+=-]{43}"/g, '""')
        .replaceAll(identity.handle, '');
      return { status: answer.status, shown };
    };

    before(() => {
      scratch = mkdtempSync(join(tmpdir(), 'keycloak-lockout-'));
      const realm = createRealm(scratch);
      [user, otherUser] = realm.identities.filter((identity) => identity.login);
      keycloak = startKeycloak(scratch, realm);
    });

    after(() => {
      try {
        keycloak?.stop();
      } finally {
        rmSync(scratch, { recursive: true, force: true });
      }
    });

    beforeEach(() => callAdmin('/attack-detection/brute-force/users', 'DELETE'));

    it('locks for thirty minutes after five failures, never permanently, and counts quick failures like the others', async () => {
      const realm = await callAdmin('');

      assert.deepEqual(
        Object.fromEntries(
          [
            'bruteForceProtected',
            'permanentLockout',
            'failureFactor',
            'waitIncrementSeconds',
            'maxFailureWaitSeconds',
            'maxDeltaTimeSeconds',
            'quickLoginCheckMilliSeconds',
            'maxSecondaryAuthFailures',
          ].map((setting) => [setting, realm[setting]]),
        ),
        {
          bruteForceProtected: true,
          permanentLockout: false,
          failureFactor: 5,
          waitIncrementSeconds: LOCK_SECONDS,
          maxFailureWaitSeconds: LOCK_SECONDS,
          maxDeltaTimeSeconds: 12 * 60 * 60,
          quickLoginCheckMilliSeconds: 0,
          maxSecondaryAuthFailures: 0,
        },
      );
    });

    it('accepts the correct password after four failures, and starts counting again from there', async () => {
      await failLogins(user, 4);
      assert.equal((await login(user, PASSWORD)).status, 200);

      await failLogins(user, 4);
      assert.equal((await login(user, PASSWORD)).status, 200);
    });

    it('refuses the correct password after five failures, with the answer of a wrong password', async () => {
      await failLogins(user, 5);

      assert.deepEqual(await login(user, PASSWORD), REFUSED);
    });

    it('leaves another user able to log in', async () => {
      await failLogins(user, 5);

      assert.equal((await login(otherUser, PASSWORD)).status, 200);
    });

    it('ends the lock thirty minutes after the fifth failure, however often the account is tried meanwhile', async () => {
      await failLogins(user, 5);
      const locked = await getFailures(user);

      await failLogins(user, 2);
      await login(user, PASSWORD);

      assert.equal(locked.failedLoginNotBefore - Math.floor(locked.lastFailure / 1000), LOCK_SECONDS);
      assert.deepEqual(await getFailures(user), locked);
      assert.deepEqual([locked.numFailures, locked.disabled], [5, true]);
    });

    it('shows on the login page of a locked account what it shows for a wrong password', async () => {
      const wrongPassword = await signInOnLoginPage(otherUser, WRONG_PASSWORD);
      await failLogins(user, 5);

      const locked = await signInOnLoginPage(user, PASSWORD);

      assert.match(wrongPassword.shown, /Invalid username or password\./);
      assert.deepEqual(locked, wrongPassword);
    });

    it('holds the limit of five when many wrong passwords of one user are sent at once', async () => {
      const answers = await Promise.all(Array.from({ length: 20 }, () => login(user, WRONG_PASSWORD)));

      assert.deepEqual(
        answers,
        Array.from({ length: 20 }, () => REFUSED),
      );
      const failures = await getFailures(user);
      assert.deepEqual([failures.numFailures, failures.disabled], [5, true]);
      assert.deepEqual(await login(user, PASSWORD), REFUSED);
    });

    it('counts the wrong passwords typed on the login page', async () => {
      for (let attempt = 0; attempt < 5; attempt += 1) {
        assert.match((await signInOnLoginPage(user, WRONG_PASSWORD)).shown, /Invalid username or password\./);
      }

      const failures = await getFailures(user);
      assert.deepEqual([failures.numFailures, failures.disabled], [5, true]);
      assert.deepEqual(await login(user, PASSWORD), REFUSED);
    });

    it('gives a token to each of many logins of one user sent at once', async () => {
      const answers = await Promise.all(Array.from({ length: 20 }, () => login(user, PASSWORD)));

      assert.deepEqual(
        answers.map((answer) => answer.status),
        Array.from({ length: 20 }, () => 200),
      );
    });

    it('still gives the orchestrator a token for its certificate', async () => {
      const directory = join(keycloak.certificates, 'transfer-orchestrator');
      const status = await new Promise((resolve, reject) => {
        const request = https.request(
          {
            host: '127.0.0.1',
            port: keycloak.tlsPort,
            path: '/realms/sagapay/protocol/openid-connect/token',
            method: 'POST',
            servername: 'keycloak',
            agent: false,
            headers: { host: 'keycloak:8443', 'content-type': 'application/x-www-form-urlencoded' },
            ca: readFileSync(join(directory, 'ca.crt')),
            cert: readFileSync(join(directory, 'tls.crt')),
            key: readFileSync(join(directory, 'tls.key')),
          },
          (response) => {
            response.resume();
            resolve(response.statusCode);
          },
        );
        request.on('error', reject);
        request.end('grant_type=client_credentials&client_id=transfer-orchestrator');
      });

      assert.equal(status, 200);
    });
  });
};

describeLockout('account lockout of the sample realm', sampleRealm);
describeLockout('account lockout of a generated load realm', generatedRealm);
