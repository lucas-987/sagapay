import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { mkdtempSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { describe, it } from 'node:test';
import { fileURLToPath } from 'node:url';

const infra = (file) => fileURLToPath(new URL(`../../${file}`, import.meta.url));

const RUN_DIRECTORY = mkdtempSync(join(tmpdir(), 'override-'));
const COMPOSE_ENVIRONMENT = join(RUN_DIRECTORY, 'compose.env');
writeFileSync(join(RUN_DIRECTORY, 'keycloak.env'), '');
writeFileSync(
  COMPOSE_ENVIRONMENT,
  [
    'LEDGER_DB_PASSWORD=a', 'ORCHESTRATOR_DB_PASSWORD=a', 'FRAUD_DB_PASSWORD=a', 'APICURIO_DB_PASSWORD=a', 'LEDGER_APP_PASSWORD=a', 'ORCHESTRATOR_APP_PASSWORD=a', 'FRAUD_APP_PASSWORD=a',
    'SCRAPER_PASSWORD=a', 'KEYCLOAK_ADMIN_PASSWORD=a', 'ORCHESTRATOR_CLIENT_ID=transfer-orchestrator',
    'SAGAPAY_FRAUD_VERIFICATION_CODE=a',
  ].join('\n'),
);

const resolvedConfig = () =>
  JSON.parse(
    execFileSync(
      'docker',
      [
        'compose', '-p', 'sagapay-load-test', '--env-file', COMPOSE_ENVIRONMENT,
        '-f', infra('docker-compose.yml'), '-f', infra('docker-compose.load.yml'),
        'config', '--format', 'json',
      ],
      {
        encoding: 'utf8',
        env: {
          ...process.env,
          SAGAPAY_SEED_MANIFEST: '/run/manifest.json',
          KEYCLOAK_REALM_DIR: '/run/realm',
          KEYCLOAK_ENV_FILE: join(RUN_DIRECTORY, 'keycloak.env'),
          SAGAPAY_CERTS_DIR: '/run/certs',
          LOAD_GATEWAY_PORT: '18080',
          LOAD_KEYCLOAK_PORT: '18180',
        },
      },
    ),
  ).services;

const publishedPorts = (service) => (service.ports ?? []).map(({ host_ip, published, target }) => `${host_ip}:${published}:${target}`);

describe('the load override of the Compose file', () => {
  const services = resolvedConfig();

  it('publishes only the gateway and Keycloak, on loopback and the ports it is given', () => {
    assert.deepEqual(
      Object.fromEntries(Object.entries(services).map(([name, service]) => [name, publishedPorts(service)]).filter(([, ports]) => ports.length > 0)),
      { 'api-gateway': ['127.0.0.1:18080:8080'], keycloak: ['127.0.0.1:18180:8180'] },
    );
  });

  it('gives Keycloak and the services that check tokens the issuer of the Keycloak port it is given', () => {
    const issuer = 'http://localhost:18180/realms/sagapay';

    assert.equal(services.keycloak.environment.KC_HOSTNAME, 'http://localhost:18180');
    for (const name of ['api-gateway', 'ledger-accounts-service', 'transfer-orchestrator']) {
      assert.equal(services[name].environment.OAUTH2_ISSUER_URI, issuer, name);
    }
  });

  it('exempts the addresses a load run can reach the gateway from, which the local stack does not', () => {
    assert.equal(services['api-gateway'].environment.GATEWAY_EXEMPT_ADDRESSES, '10.0.0.0/8,172.16.0.0/12,192.168.0.0/16');
  });

  it('turns every fraud rule off and puts the flag threshold out of reach of a score', () => {
    const rules = Object.fromEntries(
      Object.entries(services['fraud-detection-service'].environment).filter(([name]) => name.startsWith('FRAUD_RULES_')),
    );

    assert.deepEqual(rules, {
      FRAUD_RULES_AMOUNT_ROUND_WEIGHT: '0',
      FRAUD_RULES_FLAG_THRESHOLD: '1',
      FRAUD_RULES_NEW_RECIPIENT_WEIGHT: '0',
      FRAUD_RULES_VELOCITY_WEIGHT: '0',
    });
  });

  it('mounts the manifest of the run read-only into the ledger and the realm directory of the run into Keycloak', () => {
    const mount = (service, target) => services[service].volumes.find((volume) => volume.target === target);

    assert.deepEqual(
      [mount('ledger-accounts-service', '/seed/manifest.json'), mount('keycloak', '/opt/keycloak/data/import')].map(
        ({ source, read_only }) => [source, read_only],
      ),
      [['/run/manifest.json', true], ['/run/realm', true]],
    );
  });

  it('mounts the certificates of the run that are Keycloak’s, and no other service’s, read-only into Keycloak', () => {
    const { source, read_only, bind } = services.keycloak.volumes.find((volume) => volume.target === '/etc/sagapay/certs');

    assert.deepEqual([source, read_only, bind.create_host_path ?? false], ['/run/certs/keycloak', true, false]);
  });

  it('mounts the certificates of the run that are the ledger’s, and no other service’s, read-only into the ledger', () => {
    const { source, read_only, bind } = services['ledger-accounts-service'].volumes.find((volume) => volume.target === '/etc/sagapay/certs');

    assert.deepEqual([source, read_only, bind.create_host_path ?? false], ['/run/certs/ledger-accounts-service', true, false]);
  });

  it('keeps the defaults of the local stack when the override is not applied: the sample manifest and the fixed Keycloak port', () => {
    const local = JSON.parse(
      execFileSync('docker', ['compose', '--env-file', COMPOSE_ENVIRONMENT, '-f', infra('docker-compose.yml'), 'config', '--format', 'json'], {
        encoding: 'utf8',
        // A certificates directory of the caller's would stand in for the default under test.
        env: { ...process.env, SAGAPAY_CERTS_DIR: undefined, KEYCLOAK_ENV_FILE: join(RUN_DIRECTORY, 'keycloak.env') },
      }),
    ).services;

    assert.equal(
      local['ledger-accounts-service'].volumes.find((volume) => volume.target === '/seed/manifest.json').source,
      infra('seed/sample-manifest.json'),
    );
    assert.deepEqual(publishedPorts(local.keycloak), ['127.0.0.1:8180:8180']);
    assert.equal(local['api-gateway'].environment.GATEWAY_EXEMPT_ADDRESSES, undefined);
    assert.equal(local.keycloak.volumes.find((volume) => volume.target === '/etc/sagapay/certs').source, infra('certs/keycloak'));
  });
});
