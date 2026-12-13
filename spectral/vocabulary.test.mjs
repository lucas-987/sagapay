import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { runSpectral } from './lint-document.mjs';

const DOCUMENT = { openapi: '3.1.0', info: { title: 'probe', version: '1' }, paths: {} };

const COMMON_FILE = 'common/naming-vocabulary.yaml';
const LEDGER_FILE = 'ledger-accounts-service/naming-vocabulary.yaml';

const COMMON = 'readingVerbs: [get]\neventParticiples: [Posted]';

const service = (term) => `terms: [${term}]\ncommandVerbs: []`;

const vocabularies = (faulty) => ({
  [COMMON_FILE]: COMMON,
  'transfer-orchestrator/naming-vocabulary.yaml': service('Transfer'),
  'fraud-detection-service/naming-vocabulary.yaml': service('Fraud'),
  [LEDGER_FILE]: service('Account'),
  ...faulty,
});

describe('the vocabulary files', { concurrency: 4 }, () => {
  it('lets a service with no command verb read only', async () => {
    const document = {
      ...DOCUMENT,
      paths: {
        '/v1/accounts': {
          get: { operationId: 'getAccount' },
          post: { operationId: 'postAccount' },
        },
      },
    };

    const { stdout } = await runSpectral(
      'ledger-accounts-service/openapi.yaml',
      document,
      vocabularies({}),
    );

    assert.deepEqual(
      JSON.parse(stdout).map(({ message }) => message),
      ['"postAccount" must be one of get, then what it acts on'],
    );
  });

  it('stops the lint when one is missing', async () => {
    const files = vocabularies({});
    delete files[LEDGER_FILE];

    const { exitCode, stdout, stderr } = await runSpectral('openapi.yaml', DOCUMENT, files);

    assert.notEqual(exitCode, 0);
    assert.match(stdout + stderr, /ENOENT.*ledger-accounts-service\/naming-vocabulary\.yaml/);
  });

  for (const [fault, file, key, content] of [
    ['is not YAML', LEDGER_FILE, 'terms', 'terms: [Account'],
    ['has no list of terms', LEDGER_FILE, 'terms', 'commandVerbs: []'],
    ['lists no term', LEDGER_FILE, 'terms', 'terms: []\ncommandVerbs: []'],
    ['has a term that is not PascalCase', LEDGER_FILE, 'terms', 'terms: [account]'],
    ['has no list of command verbs', LEDGER_FILE, 'commandVerbs', 'terms: [Account]'],
    [
      'has a command verb that is not camelCase',
      LEDGER_FILE,
      'commandVerbs',
      'terms: [Account]\ncommandVerbs: [Post]',
    ],
    ['lists no reading verb', COMMON_FILE, 'readingVerbs', 'eventParticiples: [Posted]'],
    ['lists no participle', COMMON_FILE, 'eventParticiples', 'readingVerbs: [get]'],
  ]) {
    it(`stops the lint when one ${fault}`, async () => {
      const { exitCode, stdout, stderr } = await runSpectral(
        'openapi.yaml',
        DOCUMENT,
        vocabularies({ [file]: content }),
      );

      assert.notEqual(exitCode, 0);
      assert.ok((stdout + stderr).includes(`${file} must hold "${key}: [...]"`), stdout + stderr);
    });
  }
});
