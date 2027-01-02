import assert from 'node:assert/strict';
import { execFileSync, spawnSync } from 'node:child_process';
import { X509Certificate, createPrivateKey } from 'node:crypto';
import { cpSync, mkdtempSync, readFileSync, readdirSync, rmSync, statSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { after, before, describe, it } from 'node:test';
import { fileURLToPath } from 'node:url';

const SCRIPT = fileURLToPath(new URL('./generate-certificates.sh', import.meta.url));
const REPOSITORY_ROOT = fileURLToPath(new URL('../../..', import.meta.url));
const MILLISECONDS_PER_DAY = 24 * 60 * 60 * 1000;

const SERVICES = {
  keycloak: { usage: '1.3.6.1.5.5.7.3.1' },
  'transfer-orchestrator': { usage: '1.3.6.1.5.5.7.3.2' },
  'ledger-accounts-service': { usage: '1.3.6.1.5.5.7.3.1' },
};
const ALL_CREATED = [
  'created certificate authority',
  'created keycloak certificate',
  'created transfer-orchestrator certificate',
  'created ledger-accounts-service certificate',
];
const ALL_KEPT = ALL_CREATED.map((line) => line.replace('created', 'kept'));

const scratch = mkdtempSync(join(tmpdir(), 'certificates-'));
after(() => rmSync(scratch, { recursive: true, force: true }));

const generate = (...args) => spawnSync('sh', [SCRIPT, ...args], { encoding: 'utf8' });
const generateLines = (...args) => {
  const result = generate(...args);
  assert.equal(result.status, 0, result.stderr);
  return result.stdout.trim().split('\n');
};
const readCertificate = (path) => new X509Certificate(readFileSync(path));
// What a certificate may sign and be used to sign. Node's keyUsage only holds the extended usages.
const readConstraints = (path) =>
  execFileSync('openssl', ['x509', '-in', path, '-noout', '-ext', 'basicConstraints,keyUsage'], { encoding: 'utf8' })
    .trim()
    .split('\n')
    .map((line) => line.trim());

const listFiles = (directory) =>
  readdirSync(directory, { recursive: true, withFileTypes: true })
    .filter((entry) => entry.isFile())
    .map((entry) => join(entry.parentPath ?? entry.path, entry.name).slice(directory.length + 1))
    .sort();
const snapshot = (directory) => Object.fromEntries(listFiles(directory).map((file) => [file, readFileSync(join(directory, file), 'utf8')]));
const listChanged = (earlier, later) => Object.keys(later).filter((file) => earlier[file] !== later[file]);

const pristine = join(scratch, 'pristine');
let startedAt;
let firstRun;
before(() => {
  startedAt = Date.now();
  firstRun = generate(pristine);
});

const copyOfPristine = () => {
  const directory = mkdtempSync(join(scratch, 'copy-'));
  cpSync(pristine, directory, { recursive: true });
  return directory;
};

const openssl = (...args) => execFileSync('openssl', args, { stdio: 'pipe' });

// Replaces a service's certificate by one that differs from a generated one in a single respect.
const forge = (directory, service, { days = 365, name = service, curve = 'P-384', authority = join(directory, 'ca') } = {}) => {
  const target = join(directory, service);
  const extensions = join(scratch, 'forged.cnf');
  writeFileSync(extensions, `subjectAltName=DNS:${name}\n`);
  openssl('genpkey', '-algorithm', 'EC', '-pkeyopt', `ec_paramgen_curve:${curve}`, '-out', join(target, 'tls.key'));
  openssl('req', '-new', '-key', join(target, 'tls.key'), '-subj', `/CN=${service}`, '-out', join(scratch, 'forged.csr'));
  openssl(
    'x509', '-req', '-in', join(scratch, 'forged.csr'), '-CA', join(authority, 'ca.crt'), '-CAkey', join(authority, 'ca.key'),
    '-set_serial', '7', '-days', String(days), '-sha384', '-extfile', extensions, '-out', join(target, 'tls.crt'),
  );
};

const filesOf = (service) => ['tls.crt', 'tls.key'].map((file) => `${service}/${file}`);

describe('the certificates of a first run', () => {
  it('says it created the authority and the three certificates', () => {
    assert.equal(firstRun.status, 0, firstRun.stderr);
    assert.deepEqual(firstRun.stdout.trim().split('\n'), ALL_CREATED);
  });

  it('holds the authority and, for each service, its certificate, its key and the authority certificate', () => {
    assert.deepEqual(listFiles(pristine), [
      'ca/ca.crt', 'ca/ca.key',
      'keycloak/ca.crt', 'keycloak/tls.crt', 'keycloak/tls.key',
      'ledger-accounts-service/ca.crt', 'ledger-accounts-service/tls.crt', 'ledger-accounts-service/tls.key',
      'transfer-orchestrator/ca.crt', 'transfer-orchestrator/tls.crt', 'transfer-orchestrator/tls.key',
    ]);
  });

  it('signs the authority with its own P-384 key, for five years from now', () => {
    const authority = readCertificate(join(pristine, 'ca/ca.crt'));

    assert.equal(authority.subject, 'CN=SagaPay local CA');
    assert.equal(authority.issuer, 'CN=SagaPay local CA');
    assert.equal(authority.ca, true);
    assert.equal(authority.verify(authority.publicKey), true);
    assert.equal(authority.publicKey.asymmetricKeyDetails.namedCurve, 'secp384r1');
    assert.equal(authority.checkPrivateKey(createPrivateKey(readFileSync(join(pristine, 'ca/ca.key')))), true);
    assert.equal(Date.parse(authority.validTo) - Date.parse(authority.validFrom), 1825 * MILLISECONDS_PER_DAY);
    assert.ok(Math.abs(Date.parse(authority.validFrom) - startedAt) < 60_000, authority.validFrom);
  });

  it('lets the authority sign certificates and revocation lists only, and no further authority', () => {
    assert.deepEqual(readConstraints(join(pristine, 'ca/ca.crt')), [
      'X509v3 Basic Constraints: critical',
      'CA:TRUE, pathlen:0',
      'X509v3 Key Usage: critical',
      'Certificate Sign, CRL Sign',
    ]);
  });

  for (const service of Object.keys(SERVICES)) {
    it(`lets the key of ${service} sign its handshakes and no certificate`, () => {
      assert.deepEqual(readConstraints(join(pristine, service, 'tls.crt')), [
        'X509v3 Basic Constraints: critical',
        'CA:FALSE',
        'X509v3 Key Usage: critical',
        'Digital Signature',
      ]);
    });
  }

  for (const [service, { usage }] of Object.entries(SERVICES)) {
    it(`issues ${service} a P-384 certificate of the authority, for its Compose name, for one year`, () => {
      const authority = readCertificate(join(pristine, 'ca/ca.crt'));
      const certificate = readCertificate(join(pristine, service, 'tls.crt'));

      assert.equal(certificate.subject, `CN=${service}`);
      assert.equal(certificate.subjectAltName, `DNS:${service}`);
      assert.equal(certificate.issuer, 'CN=SagaPay local CA');
      assert.equal(certificate.verify(authority.publicKey), true);
      assert.equal(certificate.ca, false);
      assert.deepEqual(certificate.keyUsage, [usage]);
      assert.equal(certificate.publicKey.asymmetricKeyDetails.namedCurve, 'secp384r1');
      assert.equal(certificate.checkPrivateKey(createPrivateKey(readFileSync(join(pristine, service, 'tls.key')))), true);
      assert.equal(Date.parse(certificate.validTo) - Date.parse(certificate.validFrom), 365 * MILLISECONDS_PER_DAY);
      assert.ok(Math.abs(Date.parse(certificate.validFrom) - startedAt) < 60_000, certificate.validFrom);
      assert.equal(readFileSync(join(pristine, service, 'ca.crt'), 'utf8'), readFileSync(join(pristine, 'ca/ca.crt'), 'utf8'));
    });
  }

  // A container runs as another user than the host's: it reads the files of the directory mounted into
  // it, while the closed parent keeps every other user of the host out.
  it('lets only its owner into the directory, keeps the authority key to them, and lets a container read a service’s files', () => {
    const modeOf = (path) => (statSync(join(pristine, path)).mode & 0o777).toString(8);

    assert.equal(modeOf('.'), '700');
    assert.equal(modeOf('ca/ca.key'), '600');
    for (const service of Object.keys(SERVICES)) {
      assert.deepEqual(
        [service, `${service}/ca.crt`, `${service}/tls.crt`, `${service}/tls.key`].map(modeOf),
        ['755', '644', '644', '644'],
      );
    }
  });
});

describe('a later run', () => {
  it('changes nothing and says it kept everything', () => {
    const directory = copyOfPristine();
    const earlier = snapshot(directory);

    assert.deepEqual(generateLines(directory), ALL_KEPT);
    assert.deepEqual(snapshot(directory), earlier);
  });

  it('replaces the authority, every certificate and every key with --replace', () => {
    const directory = copyOfPristine();
    const earlier = snapshot(directory);

    assert.deepEqual(generateLines('--replace', directory), ALL_CREATED);
    assert.deepEqual(listChanged(earlier, snapshot(directory)), Object.keys(earlier));
  });

  const faults = {
    'expires within thirty days': (directory) => forge(directory, 'keycloak', { days: 29 }),
    'is for another name': (directory) => forge(directory, 'keycloak', { name: 'localhost' }),
    'has a key of another type': (directory) => forge(directory, 'keycloak', { curve: 'P-256' }),
    'comes from another authority': (directory) => {
      const other = mkdtempSync(join(scratch, 'other-'));
      generateLines(other);
      forge(directory, 'keycloak', { authority: join(other, 'ca') });
    },
    'has been lost': (directory) => rmSync(join(directory, 'keycloak/tls.crt')),
    'has lost its key': (directory) => rmSync(join(directory, 'keycloak/tls.key')),
    'does not match its key': (directory) => cpSync(join(directory, 'transfer-orchestrator/tls.key'), join(directory, 'keycloak/tls.key')),
  };
  for (const [fault, inject] of Object.entries(faults)) {
    it(`replaces only the certificate that ${fault}`, () => {
      const directory = copyOfPristine();
      inject(directory);
      const earlier = snapshot(directory);

      assert.deepEqual(generateLines(directory), [ALL_KEPT[0], ALL_CREATED[1], ALL_KEPT[2], ALL_KEPT[3]]);
      const later = snapshot(directory);
      assert.deepEqual(listChanged(earlier, later), filesOf('keycloak'));
      assert.equal(readCertificate(join(directory, 'keycloak/tls.crt')).subjectAltName, 'DNS:keycloak');
    });
  }

  it('keeps a certificate that still has more than thirty days left', () => {
    const directory = copyOfPristine();
    forge(directory, 'keycloak', { days: 31 });

    assert.deepEqual(generateLines(directory), ALL_KEPT);
  });

  it('restores a service’s copy of the authority certificate', () => {
    const directory = copyOfPristine();
    rmSync(join(directory, 'keycloak/ca.crt'));

    assert.deepEqual(generateLines(directory), ALL_KEPT);
    assert.deepEqual(snapshot(directory), snapshot(pristine));
  });

  const signAuthorityAgain = (directory, days) =>
    openssl(
      'req', '-x509', '-new', '-key', join(directory, 'ca/ca.key'), '-subj', '/CN=SagaPay local CA', '-days', String(days),
      '-out', join(directory, 'ca/ca.crt'),
    );

  it('keeps an authority that still outlives the life of a certificate', () => {
    const directory = copyOfPristine();
    signAuthorityAgain(directory, 366);
    const earlier = snapshot(directory);

    assert.deepEqual(generateLines(directory), ALL_KEPT);
    assert.deepEqual(
      listChanged(earlier, snapshot(directory)),
      ['keycloak/ca.crt', 'ledger-accounts-service/ca.crt', 'transfer-orchestrator/ca.crt'],
    );
  });

  const authorityFaults = {
    // A certificate must not outlive its authority.
    'an authority that expires within the life of a certificate': (directory) => signAuthorityAgain(directory, 364),
    'a lost authority key': (directory) => rmSync(join(directory, 'ca/ca.key')),
    'an authority key that does not match its certificate': (directory) =>
      cpSync(join(directory, 'keycloak/tls.key'), join(directory, 'ca/ca.key')),
  };
  for (const [fault, inject] of Object.entries(authorityFaults)) {
    it(`replaces everything after ${fault}`, () => {
      const directory = copyOfPristine();
      inject(directory);

      assert.deepEqual(generateLines(directory), ALL_CREATED);
      assert.deepEqual(listChanged(snapshot(pristine), snapshot(directory)), Object.keys(snapshot(pristine)));
    });
  }
});

describe('the command line', () => {
  const refusedArguments = { '--force': ['--force'], 'one two': ['one', 'two'], 'an empty directory name': [''] };
  for (const [name, args] of Object.entries(refusedArguments)) {
    it(`refuses ${name} with its usage, and creates nothing`, () => {
      const directory = mkdtempSync(join(scratch, 'refused-'));
      const result = spawnSync('sh', [SCRIPT, ...args], { cwd: directory, encoding: 'utf8' });

      assert.equal(result.status, 2);
      assert.equal(result.stderr, 'usage: generate-certificates.sh [--replace] [directory]\n');
      assert.equal(result.stdout, '');
      assert.deepEqual(readdirSync(directory), []);
    });
  }

  it('writes to infra/certs when no directory is given', () => {
    const copy = mkdtempSync(join(scratch, 'clone-'));
    cpSync(SCRIPT, join(copy, 'infra/scripts/certs/generate-certificates.sh'), { recursive: true });

    const result = spawnSync('sh', [join(copy, 'infra/scripts/certs/generate-certificates.sh')], { cwd: tmpdir(), encoding: 'utf8' });

    assert.equal(result.status, 0, result.stderr);
    assert.deepEqual(listFiles(join(copy, 'infra/certs')), listFiles(pristine));
  });
});

describe('the generated files of the local stack', () => {
  it('are ignored by Git', () => {
    const paths = listFiles(pristine).map((file) => `infra/certs/${file}`);

    const ignored = execFileSync('git', ['check-ignore', '--no-index', ...paths], { cwd: REPOSITORY_ROOT, encoding: 'utf8' });

    assert.deepEqual(ignored.trim().split('\n'), paths);
  });

  it('are left out of the context the images are built from', () => {
    assert.ok(readFileSync(join(REPOSITORY_ROOT, '.dockerignore'), 'utf8').split('\n').includes('infra/certs/'));
  });
});
