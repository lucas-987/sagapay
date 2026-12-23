// Runs the rule set on one document the way verify does: through the Spectral command line.
import { execFile } from 'node:child_process';
import { mkdir, mkdtemp, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const REPOSITORY = fileURLToPath(new URL('..', import.meta.url));
const SPECTRAL = join(REPOSITORY, 'node_modules/@stoplight/spectral-cli/dist/index.js');
const RULESET = join(REPOSITORY, '.spectral.js');

const writeInto = async (directory, path, content) => {
  await mkdir(dirname(join(directory, path)), { recursive: true });
  await writeFile(join(directory, path), content);
};

const run = (args, cwd) =>
  new Promise((resolve) => {
    execFile(process.execPath, [SPECTRAL, ...args], { cwd }, (error, stdout, stderr) =>
      resolve({ exitCode: error?.code ?? 0, stdout, stderr }),
    );
  });

// The rule set reads the vocabulary files from the working directory: `vocabularies` replaces the
// repository's own with the given ones, keyed by path.
export const runSpectral = async (path, document, vocabularies) => {
  const directory = await mkdtemp(join(tmpdir(), 'spectral-rules-'));
  try {
    await writeInto(directory, path, JSON.stringify(document));
    for (const [file, content] of Object.entries(vocabularies ?? {})) {
      await writeInto(directory, file, content);
    }
    return await run(
      ['lint', '--ruleset', RULESET, '--format', 'json', '--quiet', join(directory, path)],
      vocabularies ? directory : REPOSITORY,
    );
  } finally {
    await rm(directory, { recursive: true, force: true });
  }
};

// The problems of a document, as [rule, message] pairs.
export const lintDocument = async (path, document) => {
  const { exitCode, stdout, stderr } = await runSpectral(path, document);
  if (exitCode > 1) {
    throw new Error(stderr || stdout);
  }
  return JSON.parse(stdout)
    .map(({ code, message }) => [code, message])
    .sort();
};
