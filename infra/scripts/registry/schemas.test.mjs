import assert from 'node:assert/strict';
import { afterEach, describe, it } from 'node:test';
import { readRequiredSchemas, readSchemas } from './schemas.mjs';
import { createSchemaDirectories, record } from './test-support.mjs';

const directories = createSchemaDirectories();
const { directoryOf } = directories;

const parserMessageFor = (text) => {
  try {
    JSON.parse(text);
  } catch (error) {
    return error.message;
  }
};

describe('readSchemas', () => {
  afterEach(() => directories.removeAll());

  it('reads each schema file as it is written, under the full name of its record', () => {
    const directory = directoryOf({
      'B.avsc': record('dev.sample', 'B'),
      'A.avsc': `${record('dev.sample', 'A')}\n`,
      'notes.txt': 'not a schema',
    });

    assert.deepEqual(readSchemas(directory), [
      { subject: 'dev.sample.A', schema: `${record('dev.sample', 'A')}\n` },
      { subject: 'dev.sample.B', schema: record('dev.sample', 'B') },
    ]);
  });

  it('reads an empty directory as no schema', () => {
    assert.deepEqual(readSchemas(directoryOf({})), []);
  });

  const refusals = [
    ['is not a record', '{"type":"enum","namespace":"dev","name":"A"}', /^A\.avsc is not a record with a namespace and a name$/],
    ['has no namespace', '{"type":"record","name":"A"}', /^A\.avsc is not a record with a namespace and a name$/],
    ['has no name', '{"type":"record","namespace":"dev"}', /^A\.avsc is not a record with a namespace and a name$/],
    ['holds null', 'null', /^A\.avsc is not a record with a namespace and a name$/],
  ];
  for (const [fault, content, message] of refusals) {
    it(`refuses a file that ${fault}`, () => {
      assert.throws(() => readSchemas(directoryOf({ 'A.avsc': content })), { message });
    });
  }

  it('refuses a file that is not JSON, saying where it breaks', () => {
    assert.throws(() => readSchemas(directoryOf({ 'A.avsc': '{' })), {
      message: `A.avsc is not valid JSON: ${parserMessageFor('{')}`,
    });
  });

  it('refuses a directory with no schema where schemas are required', () => {
    const directory = directoryOf({ 'notes.txt': 'not a schema' });

    assert.throws(() => readRequiredSchemas(directory), { message: `no schema in ${directory}` });
  });

  it('refuses two files that define the same record', () => {
    const directory = directoryOf({ 'A.avsc': record('dev', 'A'), 'B.avsc': record('dev', 'A') });

    assert.throws(() => readSchemas(directory), { message: 'B.avsc defines dev.A, which another file already defines' });
  });
});
