import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { after, before, describe, it } from 'node:test';
import { hasDocker } from '../accounting/database-fixture.mjs';
import { generateLoadManifest } from '../seed/manifest.mjs';
import { renderPasswordEnvironment } from '../seed/realm.mjs';
import { WORKLOAD_BUNDLE, bundleWorkload } from './bundle.mjs';
import { K6_IMAGE } from './load-run.mjs';

const identities = generateLoadManifest({ count: 2, currency: 'EUR', openingBalance: '10.00' });

// `k6 inspect` runs the init context of a script, so its imports and its checks, and sends no load.
describe('the bundled workload, loaded by k6', { skip: !hasDocker }, () => {
  let directory;

  const inspectWith = (manifestIdentities) => {
    writeFileSync(join(directory, 'manifest.json'), JSON.stringify({ identities: manifestIdentities }));
    return spawnSync(
      'docker',
      [
        'run', '--rm',
        '--user', `${process.getuid()}:${process.getgid()}`,
        '-v', `${directory}:/run-data:ro`,
        K6_IMAGE,
        'inspect', '-e', 'RUN_DIRECTORY=/run-data', `/run-data/${WORKLOAD_BUNDLE}`,
      ],
      { encoding: 'utf8' },
    );
  };

  before(() => {
    directory = mkdtempSync(join(tmpdir(), 'workload-'));
    const settings = { seed: 1, currency: 'EUR', amounts: ['1.00'], hotShare: 0.2, exponent: 1.1, duplicateShare: 0.05, scenario: { executor: 'shared-iterations', vus: 1, iterations: 1 } };
    writeFileSync(join(directory, 'settings.json'), JSON.stringify(settings));
    writeFileSync(join(directory, 'keycloak.env'), renderPasswordEnvironment(identities, () => 'unused'));
    bundleWorkload(directory);
  });

  after(() => rmSync(directory, { recursive: true, force: true }));

  it('loads with a manifest of the load run', () => {
    const { status, stderr } = inspectWith(identities);
    assert.equal(status, 0, stderr);
  });

  it('refuses a manifest that breaks its schema, with the reason the schema gives', () => {
    const { status, stderr } = inspectWith([{ ...identities[0], currency: 'euro' }, identities[1]]);
    assert.notEqual(status, 0);
    assert.match(stderr, /identity 0: currency must be three capital letters/);
  });
});
