import { readFileSync, readdirSync } from 'node:fs';
import { join } from 'node:path';

const SCHEMA_EXTENSION = '.avsc';

const parseRecord = (name, text) => {
  let record;
  try {
    record = JSON.parse(text);
  } catch (error) {
    throw new Error(`${name} is not valid JSON: ${error.message}`, { cause: error });
  }
  if (record?.type !== 'record' || !record.namespace || !record.name) {
    throw new Error(`${name} is not a record with a namespace and a name`);
  }
  return record;
};

// A schema's subject is the full name of its record, so a producer finds it from the record alone,
// whatever the topic it publishes to.
export const readSchemas = (directory) => {
  const subjects = new Set();
  return readdirSync(directory)
    .filter((name) => name.endsWith(SCHEMA_EXTENSION))
    .sort()
    .map((name) => {
      const schema = readFileSync(join(directory, name), 'utf8');
      const record = parseRecord(name, schema);
      const subject = `${record.namespace}.${record.name}`;
      if (subjects.has(subject)) {
        throw new Error(`${name} defines ${subject}, which another file already defines`);
      }
      subjects.add(subject);
      return { subject, schema };
    });
};

// For a directory whose emptiness is a mistake: nothing would be registered or compared.
export const readRequiredSchemas = (directory) => {
  const schemas = readSchemas(directory);
  if (schemas.length === 0) {
    throw new Error(`no schema in ${directory}`);
  }
  return schemas;
};
