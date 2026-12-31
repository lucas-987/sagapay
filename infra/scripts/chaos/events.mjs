import { LIST_LIMIT } from './limits.mjs';
import { KAFKA_SERVICE } from './names.mjs';

const BOOTSTRAP_SERVER = 'localhost:9092';
// The consumer gives up when the topic stays silent this long, so that a topic holding fewer records than its
// offsets say ends the reading instead of blocking it.
const IDLE_TIMEOUT_MS = 30000;

// One line per record: the value of its `ce_id` header, or a dash when it has none. Only the headers are printed,
// and only the id is kept, so that the output of a long run stays small.
const READ_IDS_SCRIPT =
  'set -o pipefail; ' +
  `/opt/kafka/bin/kafka-console-consumer.sh --bootstrap-server ${BOOTSTRAP_SERVER} --topic "$1" --from-beginning ` +
  `--max-messages "$2" --timeout-ms ${IDLE_TIMEOUT_MS} --formatter-property print.headers=true ` +
  '--formatter-property print.key=false --formatter-property print.value=false ' +
  "| sed 's/.*ce_id:\\([^,]*\\).*/\\1/; t; s/.*/-/'";

const splitLines = (text) => text.split('\n').filter((line) => line !== '');

// The offsets are printed as `topic:partition:offset`. A topic of a run holds every record written to it since the
// stack was created, so the end offsets add up to its number of records.
const countRecords = ({ compose, topic }) => {
  const printed = compose.exec(KAFKA_SERVICE, [
    '/opt/kafka/bin/kafka-get-offsets.sh',
    '--bootstrap-server',
    BOOTSTRAP_SERVER,
    '--topic',
    topic,
  ]);
  const lines = splitLines(printed);
  const offsets = lines.map((line) => Number(line.split(':')[2]));
  if (lines.length === 0 || offsets.some((offset) => !Number.isInteger(offset))) {
    throw new Error(`Kafka printed no offset of ${topic}: ${JSON.stringify(printed)}`);
  }
  return offsets.reduce((total, offset) => total + offset, 0);
};

export const readPublishedEventIds = ({ compose, topic }) => {
  const records = countRecords({ compose, topic });
  if (records === 0) {
    return [];
  }
  const ids = splitLines(compose.exec(KAFKA_SERVICE, ['sh', '-c', READ_IDS_SCRIPT, 'sh', topic, String(records)]));
  if (ids.length < records) {
    throw new Error(`read ${ids.length} of the ${records} records of ${topic}`);
  }
  return ids;
};

// An event is delivered at least once, so a second record of it is counted and accepted.
export const compareOutboxWithTopic = ({ events, publishedIds }) => {
  const counts = new Map();
  for (const id of publishedIds) {
    counts.set(id, (counts.get(id) ?? 0) + 1);
  }
  return {
    stored: events.length,
    records: publishedIds.length,
    duplicated: [...counts.values()].filter((count) => count > 1).length,
    missing: events.filter(({ id }) => !counts.has(id)),
  };
};

const formatOutbox = ({ outbox, topic, missing }) => [
  `FAIL ${outbox}: ${missing.length} event(s) missing from ${topic}`,
  ...missing.slice(0, LIST_LIMIT).map(({ id, type, aggregateId }) => `  ${id} ${type} of transfer ${aggregateId}`),
  ...(missing.length > LIST_LIMIT ? [`  and ${missing.length - LIST_LIMIT} more`] : []),
];

export const formatMissingEvents = (comparisons) => {
  const incomplete = comparisons.filter(({ missing }) => missing.length > 0);
  const total = incomplete.reduce((sum, { missing }) => sum + missing.length, 0);
  return [`${total} event(s) of the outboxes are not in Kafka`, ...incomplete.flatMap(formatOutbox)].join('\n');
};

export const countEventsStoredDuringOutage = ({ events, outage }) => {
  // Counted from the broker being down: an event stored while it was still being stopped proves nothing.
  const [stoppedAt, restartedAt] = [new Date(outage.downAt), new Date(outage.restartedAt)];
  return events.filter(({ createdAt }) => new Date(createdAt) >= stoppedAt && new Date(createdAt) <= restartedAt).length;
};
