// What the tests of the registry scripts share: running a script and building schema directories.
import { execFile } from 'node:child_process';
import { mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';

export const runScript = (script, args, environment) =>
  new Promise((resolve) => {
    execFile(process.execPath, [script, ...args], { env: environment }, (error, stdout, stderr) =>
      resolve({ exitCode: error?.code ?? 0, stdout, stderr }),
    );
  });

export const record = (namespace, name) => JSON.stringify({ type: 'record', namespace, name, fields: [] });

export const createSchemaDirectories = () => {
  const directories = [];
  return {
    directoryOf: (files) => {
      const directory = mkdtempSync(join(tmpdir(), 'schemas-'));
      directories.push(directory);
      for (const [name, content] of Object.entries(files)) {
        writeFileSync(join(directory, name), content);
      }
      return directory;
    },
    removeAll: () => directories.splice(0).forEach((directory) => rmSync(directory, { recursive: true })),
  };
};
