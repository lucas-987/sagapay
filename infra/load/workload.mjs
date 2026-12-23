// The k6 entry point of the load run. The run script writes the run's files into one directory,
// mounted at RUN_DIRECTORY: the settings, the manifest, the passwords of its identities and the
// bundle of this script, which is what k6 runs.
import exec from 'k6/execution';
import http from 'k6/http';
import { check } from 'k6';
import { Counter } from 'k6/metrics';
import { parseManifest } from '../scripts/seed/manifest.mjs';
import { parsePasswordEnvironment } from '../scripts/seed/realm.mjs';
import { createSubmissionPlanner } from './plan.mjs';
import { getSubmissionCount } from './profiles.mjs';
import { getTransferOutcome, mapTokenResponseToToken } from './responses.mjs';
import { createTokenCache } from './tokens.mjs';

const RUN_DIRECTORY = __ENV.RUN_DIRECTORY;
if (RUN_DIRECTORY === undefined) {
  throw new Error('RUN_DIRECTORY must name the directory of the run: the run script sets it');
}
const MILLISECONDS_PER_SECOND = 1000;

const settings = JSON.parse(open(`${RUN_DIRECTORY}/settings.json`));
const identities = parseManifest(open(`${RUN_DIRECTORY}/manifest.json`), `${RUN_DIRECTORY}/manifest.json`).filter(
  (identity) => identity.login,
);
const passwords = parsePasswordEnvironment(open(`${RUN_DIRECTORY}/keycloak.env`), identities);
const handleById = Object.fromEntries(identities.map((identity) => [identity.id, identity.handle]));

const transfersAccepted = new Counter('transfers_accepted');
const transfersRefused = new Counter('transfers_refused');
const duplicatesSent = new Counter('duplicates_sent');
const unauthorizedResponses = new Counter('unauthorized_responses');

export const options = {
  scenarios: { workload: settings.scenario },
  // Every planned submission must be accepted: an iteration that aborts or is dropped fails the run.
  thresholds: {
    transfers_accepted: [`count==${getSubmissionCount({ scenario: settings.scenario })}`],
    transfers_refused: ['count==0'],
    unauthorized_responses: ['count==0'],
  },
  setupTimeout: '10m',
};

const planner = createSubmissionPlanner({
  seed: settings.seed,
  accounts: identities.map((identity) => identity.id),
  hotShare: settings.hotShare,
  exponent: settings.exponent,
  duplicateShare: settings.duplicateShare,
  currency: settings.currency,
  amounts: settings.amounts,
});

const requestToken = (form) => {
  const response = http.post(settings.tokenUrl, { client_id: settings.clientId, ...form });
  if (response.status !== 200) {
    return null;
  }
  return mapTokenResponseToToken(response.json(), Date.now());
};

const login = (handle) => {
  const token = requestToken({ grant_type: 'password', username: handle, password: passwords[handle] });
  if (token === null) {
    throw new Error(`no token for ${handle}: the identity provider refused the login`);
  }
  return token;
};

const refresh = (refreshToken) => requestToken({ grant_type: 'refresh_token', refresh_token: refreshToken });

export function setup() {
  const tokens = {};
  for (const identity of identities) {
    tokens[identity.handle] = login(identity.handle);
  }
  return { tokens };
}

let tokenCache;

export default function ({ tokens }) {
  tokenCache ??= createTokenCache({
    login,
    refresh,
    now: Date.now,
    marginMs: settings.tokenMarginSeconds * MILLISECONDS_PER_SECOND,
    initial: tokens,
  });
  const submission = planner.planAt(exec.scenario.iterationInTest);
  const response = http.post(
    `${settings.gatewayUrl}/v1/transfers`,
    JSON.stringify({ toUserId: submission.recipientId, amount: submission.amount }),
    {
      headers: {
        Authorization: `Bearer ${tokenCache.getAccessToken(handleById[submission.senderId])}`,
        'Content-Type': 'application/json',
        'Idempotency-Key': submission.idempotencyKey,
      },
    },
  );
  const outcome = getTransferOutcome({ status: response.status, duplicateOf: submission.duplicateOf });
  check(response, { 'the transfer is accepted': () => outcome.isAccepted });
  (outcome.isAccepted ? transfersAccepted : transfersRefused).add(1);
  if (outcome.isUnauthorized) {
    unauthorizedResponses.add(1);
  }
  if (outcome.isDuplicate) {
    duplicatesSent.add(1);
  }
}

export function handleSummary(data) {
  const summary = JSON.stringify({ settings, metrics: data.metrics }, null, 2);
  return { [`${RUN_DIRECTORY}/summary.json`]: summary, stdout: `${summary}\n` };
}
