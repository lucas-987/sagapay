const SECONDS_PER_UNIT = { s: 1, m: 60, h: 3600 };
const DURATION_PATTERN = /^(\d+)([smh])$/;

export const PROFILES = {
  functional: {
    identities: 20,
    scenario: { executor: 'shared-iterations', vus: 5, iterations: 200, maxDuration: '5m' },
  },
  reference: {
    identities: 1000,
    scenario: {
      executor: 'constant-arrival-rate',
      rate: 1000,
      timeUnit: '1s',
      duration: '5m',
      preAllocatedVUs: 500,
      maxVUs: 2000,
    },
  },
};

const getDurationSeconds = (duration) => {
  const match = DURATION_PATTERN.exec(duration);
  if (match === null) {
    throw new RangeError(`the duration ${duration} must be a whole number of seconds, minutes or hours: 30s, 5m or 1h`);
  }
  return Number.parseInt(match[1], 10) * SECONDS_PER_UNIT[match[2]];
};

export const getSubmissionCount = ({ scenario }) =>
  scenario.executor === 'shared-iterations' ? scenario.iterations : scenario.rate * getDurationSeconds(scenario.duration);
