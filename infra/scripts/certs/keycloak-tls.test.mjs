import assert from 'node:assert/strict';
import { execFileSync, spawnSync } from 'node:child_process';
import { createHash, randomBytes } from 'node:crypto';
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import http from 'node:http';
import https from 'node:https';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { after, before, describe, it } from 'node:test';
import { fileURLToPath } from 'node:url';

const infra = (file) => fileURLToPath(new URL(`../../${file}`, import.meta.url));

const PROJECT = `${process.env.COMPOSE_PROJECT_NAME ?? 'sagapay'}-tls-test-${process.pid}`;
const ISSUER = 'http://localhost:8180/realms/sagapay';
const DISCOVERY = '/realms/sagapay/.well-known/openid-configuration';
const START_TIMEOUT_SECONDS = 240;

const scratch = mkdtempSync(join(tmpdir(), 'keycloak-tls-'));
const certificates = join(scratch, 'certs');
const otherCertificates = join(scratch, 'other-certs');
const override = join(scratch, 'override.yml');
const keycloakEnvironment = join(scratch, 'keycloak.env');

const environment = {
  ...process.env,
  SAGAPAY_CERTS_DIR: certificates,
  KEYCLOAK_ENV_FILE: keycloakEnvironment,
  SCRAPER_PASSWORD: 'test-scraper-password',
  ORCHESTRATOR_CLIENT_SECRET: 'test-client-secret',
  KEYCLOAK_ADMIN_PASSWORD: 'test-admin-password',
};

const compose = (...args) =>
  execFileSync('docker', ['compose', '-p', PROJECT, '-f', infra('docker-compose.yml'), '-f', override, ...args], {
    env: environment,
    encoding: 'utf8',
    stdio: 'pipe',
  });
const getPublishedPort = (port) => Number(compose('port', 'keycloak', String(port)).trim().split(':').at(-1));

let httpPort;
let tlsPort;

before(() => {
  for (const directory of [certificates, otherCertificates]) {
    execFileSync('sh', [infra('scripts/certs/generate-certificates.sh'), directory], { stdio: 'pipe' });
  }
  // Loopback ports of the test's own, so that it runs beside a local stack.
  writeFileSync(override, 'services:\n  keycloak:\n    ports: !override\n      - "127.0.0.1::8180"\n      - "127.0.0.1::8443"\n');
  writeFileSync(
    keycloakEnvironment,
    ['GINA', 'HUGO', 'INES', 'JULIEN', 'MARCO'].map((name) => `${name}_PASSWORD=test-password\n`).join(''),
  );
  compose('up', '--detach', '--wait', '--wait-timeout', String(START_TIMEOUT_SECONDS), 'keycloak');
  httpPort = getPublishedPort(8180);
  tlsPort = getPublishedPort(8443);
});

after(() => {
  try {
    compose('down', '--volumes', '--remove-orphans');
  } finally {
    rmSync(scratch, { recursive: true, force: true });
  }
});

const send = (transport, options, body) =>
  new Promise((resolve, reject) => {
    const request = transport.request({ host: '127.0.0.1', agent: false, ...options }, (response) => {
      const chunks = [];
      response.on('data', (chunk) => chunks.push(chunk));
      response.on('end', () => resolve({ status: response.statusCode, body: Buffer.concat(chunks).toString('utf8') }));
    });
    request.on('error', reject);
    request.end(body);
  });

// A client of the Compose network: it calls Keycloak by its service name and trusts the local authority.
const sendOverTls = ({ path, method = 'GET', headers = {}, body, clientDirectory }) =>
  send(
    https,
    {
      port: tlsPort,
      path,
      method,
      servername: 'keycloak',
      headers: { host: 'keycloak:8443', ...headers },
      ca: readFileSync(join(certificates, 'keycloak/ca.crt')),
      ...(clientDirectory === undefined
        ? {}
        : { cert: readFileSync(join(clientDirectory, 'tls.crt')), key: readFileSync(join(clientDirectory, 'tls.key')) }),
    },
    body,
  );

const readIssuer = ({ status, body }) => [status, JSON.parse(body).issuer];

describe('the TLS address of Keycloak in Compose', () => {
  it('answers a client that trusts the local authority by its internal name, with the public issuer', async () => {
    assert.deepEqual(readIssuer(await sendOverTls({ path: DISCOVERY })), [200, ISSUER]);
  });

  it('gives a token over TLS the public issuer', async () => {
    const response = await sendOverTls({
      path: '/realms/sagapay/protocol/openid-connect/token',
      method: 'POST',
      headers: { 'content-type': 'application/x-www-form-urlencoded' },
      body: 'grant_type=password&client_id=sagapay-cli&username=marco&password=test-password',
    });

    assert.equal(response.status, 200, response.body);
    const claims = JSON.parse(Buffer.from(JSON.parse(response.body).access_token.split('.')[1], 'base64url'));
    assert.equal(claims.iss, ISSUER);
  });

  it('asks for a client certificate of the local authority and of no other', () => {
    const handshake = spawnSync('openssl', ['s_client', '-connect', `127.0.0.1:${tlsPort}`, '-servername', 'keycloak'], {
      input: '',
      encoding: 'utf8',
      timeout: 20_000,
    });

    const requested = /Acceptable client certificate CA names\n([\s\S]*?)\n(?:Client Certificate Types|Requested Signature)/.exec(
      handshake.stdout,
    );
    assert.deepEqual(requested?.[1].split('\n'), ['CN = SagaPay local CA'], handshake.stdout);
  });

  it('accepts a client certificate of the local authority', async () => {
    const response = await sendOverTls({ path: DISCOVERY, clientDirectory: join(certificates, 'transfer-orchestrator') });

    assert.deepEqual(readIssuer(response), [200, ISSUER]);
  });

  it('refuses a client certificate of another authority', async () => {
    await assert.rejects(sendOverTls({ path: DISCOVERY, clientDirectory: join(otherCertificates, 'transfer-orchestrator') }), {
      // The TLS alert certificate_unknown; the wording around the number depends on the OpenSSL of Node.
      message: /SSL alert number 46/,
    });
  });
});

describe('the public address of Keycloak in Compose', () => {
  it('serves the login page of the frontend to a browser, which has no certificate', async () => {
    const challenge = createHash('sha256').update(randomBytes(32)).digest('base64url');
    const query = new URLSearchParams({
      client_id: 'sagapay-frontend',
      response_type: 'code',
      scope: 'openid',
      redirect_uri: 'http://localhost:8088/auth/callback',
      code_challenge: challenge,
      code_challenge_method: 'S256',
    });

    const response = await send(http, { port: httpPort, path: `/realms/sagapay/protocol/openid-connect/auth?${query}` });

    assert.equal(response.status, 200, response.body);
    assert.match(response.body, /id="kc-form-login"/);
  });

  it('names the same issuer', async () => {
    assert.deepEqual(readIssuer(await send(http, { port: httpPort, path: DISCOVERY })), [200, ISSUER]);
  });
});
