import { execFileSync } from 'node:child_process';
import { chmodSync, mkdirSync, writeFileSync } from 'node:fs';
import { basename, join, relative, isAbsolute } from 'node:path';
import { fileURLToPath } from 'node:url';
import { PROFILES, getSubmissionCount } from '../../load/profiles.mjs';
import { generateLoadManifest } from '../seed/manifest.mjs';
import { generateRealm, renderPasswordEnvironment } from '../seed/realm.mjs';

const CERTIFICATES_SCRIPT = fileURLToPath(new URL('../certs/generate-certificates.sh', import.meta.url));
const CURRENCY = 'EUR';
const AMOUNTS = ['1.00', '2.50', '5.00', '10.00'];
const RUN_DIRECTORY_MODE = 0o700;
const SECRET_FILE_MODE = 0o600;
const CONTAINER_READABLE_MODE = 0o644;
const HOT_SHARE = 0.2;
const ZIPF_EXPONENT = 1.1;
const DUPLICATE_SHARE = 0.05;
const TOKEN_MARGIN_SECONDS = 60;
const CLI_CLIENT_ID = 'sagapay-cli';
const ORCHESTRATOR_CLIENT_ID = 'transfer-orchestrator';
const TOKEN_PATH = '/realms/sagapay/protocol/openid-connect/token';

const SECRET_VARIABLES = [
  'LEDGER_DB_PASSWORD',
  'ORCHESTRATOR_DB_PASSWORD',
  'FRAUD_DB_PASSWORD',
  'APICURIO_DB_PASSWORD',
  'LEDGER_APP_PASSWORD',
  'ORCHESTRATOR_APP_PASSWORD',
  'FRAUD_APP_PASSWORD',
  'FRAUD_CONNECTOR_PASSWORD',
  'ORCHESTRATOR_CONNECTOR_PASSWORD',
  'SCRAPER_PASSWORD',
  'KEYCLOAK_ADMIN_PASSWORD',
];

export const getProjectName = (runDirectory) => `sagapay-load-${basename(runDirectory).toLowerCase().replace(/[^a-z0-9_-]/g, '-')}`;

const isInside = (directory, parent) => {
  const path = relative(parent, directory);
  return path === '' || (!path.startsWith('..') && !isAbsolute(path));
};

// Each submission can come from one sender at most, so one identity holds enough for all of them.
const computeOpeningBalance = (profile) => (getSubmissionCount(profile) * Math.max(...AMOUNTS.map(Number))).toFixed(2);

export const prepareRunFiles = ({ profileName, seed, runDirectory, repositoryRoot, baseRealm, ports, createPassword, observability = false }) => {
  const profile = PROFILES[profileName];
  if (profile === undefined) {
    throw new RangeError(`unknown profile ${profileName}: use ${Object.keys(PROFILES).join(' or ')}`);
  }
  if (isInside(runDirectory, repositoryRoot)) {
    throw new RangeError(
      `the run directory ${runDirectory} is inside the repository ${repositoryRoot}: choose one outside it`,
    );
  }
  const files = {
    manifest: join(runDirectory, 'manifest.json'),
    realmDirectory: join(runDirectory, 'realm'),
    keycloakEnvironment: join(runDirectory, 'keycloak.env'),
    certificatesDirectory: join(runDirectory, 'certs'),
    composeEnvironment: join(runDirectory, 'compose.env'),
    settings: join(runDirectory, 'settings.json'),
    snapshot: join(runDirectory, 'snapshot.json'),
  };
  const identities = generateLoadManifest({
    count: profile.identities,
    currency: CURRENCY,
    openingBalance: computeOpeningBalance(profile),
  });
  const composeVariables = [
    ...SECRET_VARIABLES.map((name) => `${name}=${createPassword()}`),
    `ORCHESTRATOR_CLIENT_ID=${ORCHESTRATOR_CLIENT_ID}`,
    `SAGAPAY_FRAUD_VERIFICATION_CODE=${createPassword()}`,
    ...(observability
      ? [`GRAFANA_ADMIN_PASSWORD=${createPassword()}`, `ORCHESTRATOR_OUTBOX_MONITOR_PASSWORD=${createPassword()}`, `FRAUD_OUTBOX_MONITOR_PASSWORD=${createPassword()}`]
      : []),
  ];
  const settings = {
    profile: profileName,
    seed,
    identities: profile.identities,
    currency: CURRENCY,
    amounts: AMOUNTS,
    hotShare: HOT_SHARE,
    exponent: ZIPF_EXPONENT,
    duplicateShare: DUPLICATE_SHARE,
    tokenMarginSeconds: TOKEN_MARGIN_SECONDS,
    clientId: CLI_CLIENT_ID,
    scenario: profile.scenario,
    gatewayUrl: `http://localhost:${ports.gateway}`,
    tokenUrl: `http://localhost:${ports.keycloak}${TOKEN_PATH}`,
  };

  // Only the owner enters the run directory, so no other user of the host reaches what it holds. The
  // file of the users' passwords is still readable by all: Keycloak's container mounts it with these
  // permissions and runs as a user of its own. The manifest and the realm hold no secret.
  mkdirSync(runDirectory, { recursive: true, mode: RUN_DIRECTORY_MODE });
  mkdirSync(files.realmDirectory, { recursive: true });
  writeFileSync(files.manifest, `${JSON.stringify({ identities }, null, 2)}\n`);
  writeFileSync(join(files.realmDirectory, 'sagapay-realm.json'), `${JSON.stringify(generateRealm(baseRealm, identities), null, 2)}\n`);
  writeFileSync(files.keycloakEnvironment, renderPasswordEnvironment(identities, createPassword));
  // The mode given at creation is narrowed by the umask, which chmod ignores.
  chmodSync(files.keycloakEnvironment, CONTAINER_READABLE_MODE);
  writeFileSync(files.composeEnvironment, `${composeVariables.join('\n')}\n`, { mode: SECRET_FILE_MODE });
  // Its own output would mix with the settings the command prints.
  execFileSync('sh', [CERTIFICATES_SCRIPT, files.certificatesDirectory], { stdio: 'pipe' });
  writeFileSync(files.settings, `${JSON.stringify(settings, null, 2)}\n`);

  return { project: getProjectName(runDirectory), files, settings };
};
