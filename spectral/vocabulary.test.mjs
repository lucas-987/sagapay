import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { runSpectral } from './lint-document.mjs';

const DOCUMENT = { openapi: '3.1.0', info: { title: 'probe', version: '1' }, paths: {} };

const LEDGER_FILE = 'ledger-accounts-service/naming-vocabulary.yaml';

const vocabularies = (ledger) => ({
  'transfer-orchestrator/naming-vocabulary.yaml': 'terms: [Transfer]',
  'fraud-detection-service/naming-vocabulary.yaml': 'terms: [Fraud]',
  ...(ledger === undefined ? {} : { [LEDGER_FILE]: ledger }),
});

describe('the vocabulary files', { concurrency: 4 }, () => {
  it('stops the lint when one is missing', async () => {
    const { exitCode, stdout, stderr } = await runSpectral(
      'openapi.yaml',
      DOCUMENT,
      vocabularies(undefined),
    );

    assert.notEqual(exitCode, 0);
    assert.match(stdout + stderr, /ENOENT.*ledger-accounts-service\/naming-vocabulary\.yaml/);
  });

  for (const [fault, content] of [
    ['is not YAML', 'terms: [Account'],
    ['has no list of terms', 'words: [Account]'],
    ['lists no term', 'terms: []'],
    ['has a term that is not PascalCase', 'terms: [account]'],
  ]) {
    it(`stops the lint when one ${fault}`, async () => {
      const { exitCode, stdout, stderr } = await runSpectral(
        'openapi.yaml',
        DOCUMENT,
        vocabularies(content),
      );

      assert.notEqual(exitCode, 0);
      assert.ok((stdout + stderr).includes(`${LEDGER_FILE} must hold`), stdout + stderr);
    });
  }
});
