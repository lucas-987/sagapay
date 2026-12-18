import { parseArgs } from 'node:util';

const DEFAULTS = {
  startupTimeoutSeconds: 600,
  recoveryTimeoutSeconds: 300,
  observeTimeoutSeconds: 120,
  outageAfterCompleted: 10,
  outageSeconds: 10,
  workloadTimeoutSeconds: 900,
};

const WHOLE_NUMBER = /^\d+$/;

const parseWholeNumber = (option, text, minimum) => {
  if (!WHOLE_NUMBER.test(text) || Number.parseInt(text, 10) < minimum) {
    throw new RangeError(
      `--${option} must be a ${minimum === 0 ? 'whole number' : 'positive whole number'}, got ${JSON.stringify(text)}`,
    );
  }
  return Number.parseInt(text, 10);
};

export const parseChaosSettings = (argv) => {
  const { values } = parseArgs({
    args: argv,
    options: {
      profile: { type: 'string', default: 'functional' },
      seed: { type: 'string', default: '1' },
      'run-dir': { type: 'string' },
      keep: { type: 'boolean', default: false },
      'startup-timeout-seconds': { type: 'string', default: String(DEFAULTS.startupTimeoutSeconds) },
      'recovery-timeout-seconds': { type: 'string', default: String(DEFAULTS.recoveryTimeoutSeconds) },
      'observe-timeout-seconds': { type: 'string', default: String(DEFAULTS.observeTimeoutSeconds) },
      'outage-after-completed': { type: 'string', default: String(DEFAULTS.outageAfterCompleted) },
      'outage-seconds': { type: 'string', default: String(DEFAULTS.outageSeconds) },
      'workload-timeout-seconds': { type: 'string', default: String(DEFAULTS.workloadTimeoutSeconds) },
    },
  });
  return {
    profile: values.profile,
    seed: parseWholeNumber('seed', values.seed, 0),
    runDirectory: values['run-dir'],
    keep: values.keep,
    startupTimeoutSeconds: parseWholeNumber('startup-timeout-seconds', values['startup-timeout-seconds'], 1),
    recoveryTimeoutSeconds: parseWholeNumber('recovery-timeout-seconds', values['recovery-timeout-seconds'], 1),
    observeTimeoutSeconds: parseWholeNumber('observe-timeout-seconds', values['observe-timeout-seconds'], 1),
    outageAfterCompleted: parseWholeNumber('outage-after-completed', values['outage-after-completed'], 1),
    outageSeconds: parseWholeNumber('outage-seconds', values['outage-seconds'], 1),
    workloadTimeoutSeconds: parseWholeNumber('workload-timeout-seconds', values['workload-timeout-seconds'], 1),
  };
};
