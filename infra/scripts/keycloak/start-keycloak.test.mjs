import assert from 'node:assert/strict';
import { execFileSync, spawnSync } from 'node:child_process';
import { chmodSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { after, before, beforeEach, describe, it } from 'node:test';
import { fileURLToPath } from 'node:url';

const infra = (file) => fileURLToPath(new URL(`../../${file}`, import.meta.url));

// Stands for Keycloak: it prints its arguments, then the passwords its environment holds.
const KEYCLOAK_STUB = `#!/bin/bash
printf 'argument %s\\n' "$@"
for name in $(compgen -e); do
  case $name in *_PASSWORD) printf '%s=[%s]\\n' "$name" "\${!name}" ;; esac
done
`;

const scratch = mkdtempSync(join(tmpdir(), 'start-keycloak-'));
const stub = join(scratch, 'kc.sh');
let image;
let secrets;

before(() => {
  const compose = execFileSync(
    'docker',
    ['compose', '-f', infra('docker-compose.yml'), 'config', '--format', 'json', 'keycloak'],
    { encoding: 'utf8', stdio: 'pipe' },
  );
  image = JSON.parse(compose).services.keycloak.image;
  // A run that pulls the image itself reports it on its standard error, which is asserted whole.
  if (spawnSync('docker', ['image', 'inspect', image], { stdio: 'ignore' }).status !== 0) {
    execFileSync('docker', ['pull', '--quiet', image], { stdio: 'pipe' });
  }
  // The container's user is not the host's: it has to be able to enter and read what is mounted.
  chmodSync(scratch, 0o755);
  writeFileSync(stub, KEYCLOAK_STUB);
  chmodSync(stub, 0o755);
});

beforeEach(() => {
  secrets = mkdtempSync(join(scratch, 'secrets-'));
  chmodSync(secrets, 0o755);
});

after(() => rmSync(scratch, { recursive: true, force: true }));

const writeSecret = (name, content) => {
  writeFileSync(join(secrets, name), content);
  chmodSync(join(secrets, name), 0o644);
};

const startKeycloak = () => {
  const { status, stdout, stderr } = spawnSync(
    'docker',
    [
      'run', '--rm', '--network', 'none',
      '-v', `${infra('scripts/keycloak/start-keycloak.sh')}:/opt/sagapay/start-keycloak.sh:ro`,
      '-v', `${stub}:/opt/keycloak/bin/kc.sh:ro`,
      '-v', `${secrets}:/run/secrets:ro`,
      '--entrypoint', '/bin/bash', image,
      '/opt/sagapay/start-keycloak.sh', 'start-dev', '--import-realm',
    ],
    { encoding: 'utf8' },
  );
  return { status, stdout, stderr };
};

const refusal = (message) => ({ status: 1, stdout: '', stderr: `${message}\n` });

describe('the start script of Keycloak', () => {
  it('hands every password over as it is written and starts Keycloak with its arguments', () => {
    writeSecret('keycloak_admin_password', 'admin password\n');
    writeSecret(
      'keycloak.env',
      [
        '# a comment',
        '   # an indented comment',
        '',
        '   ',
        'GINA_PASSWORD=$(echo evaluated) `echo evaluated` $HOME',
        'HUGO_PASSWORD="quoted" \\backslash a=b ; exit 3\r',
        'INES_PASSWORD=',
        'MARCO_PASSWORD=last line with no line break',
      ].join('\n'),
    );

    const { status, stdout, stderr } = startKeycloak();

    assert.deepEqual(
      { status, stdout: stdout.split('\n').sort(), stderr },
      {
        status: 0,
        stdout: [
          '',
          'GINA_PASSWORD=[$(echo evaluated) `echo evaluated` $HOME]',
          'HUGO_PASSWORD=["quoted" \\backslash a=b ; exit 3]',
          'INES_PASSWORD=[]',
          'KC_BOOTSTRAP_ADMIN_PASSWORD=[admin password]',
          'MARCO_PASSWORD=[last line with no line break]',
          'argument --import-realm',
          'argument start-dev',
        ],
        stderr: '',
      },
    );
  });

  for (const [missing, present] of [
    ['keycloak_admin_password', 'keycloak.env'],
    ['keycloak.env', 'keycloak_admin_password'],
  ]) {
    it(`refuses to start without the file ${missing}`, () => {
      writeSecret(present, 'GINA_PASSWORD=unused\n');

      assert.deepEqual(startKeycloak(), refusal(`cannot read /run/secrets/${missing}`));
    });
  }

  for (const [content, state] of [
    ['', 'empty'],
    ['\n', 'a line break only'],
  ]) {
    it(`refuses an administrator password file that is ${state}`, () => {
      writeSecret('keycloak_admin_password', content);
      writeSecret('keycloak.env', 'GINA_PASSWORD=unused\n');

      assert.deepEqual(startKeycloak(), refusal('empty keycloak_admin_password'));
    });
  }

  for (const line of ['secretpassword', '-p', 'secret password=value', '1SECRET=value', '=secretpassword']) {
    it(`refuses the line [${line}] and does not print it`, () => {
      writeSecret('keycloak_admin_password', 'admin-password');
      writeSecret('keycloak.env', `GINA_PASSWORD=value\n${line}\n`);

      assert.deepEqual(startKeycloak(), refusal('keycloak.env: line 2 is not NAME=value'));
    });
  }
});
