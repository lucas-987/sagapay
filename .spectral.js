/*
 * The names of the contracts (ADR 0033). buf.yaml holds the protobuf rules buf knows; the verb of
 * an RPC is checked here, on the descriptor set buf builds, so that a service's verbs are written
 * once for its REST operations and its RPCs.
 */
import { aas3_0, oas3_1 } from '@stoplight/spectral-formats';
import { casing, pattern } from '@stoplight/spectral-functions';
import { oas } from '@stoplight/spectral-rulesets';

const READING_VERBS = ['get', 'find', 'list', 'lookup', 'compute'];

// A service without an entry may only read: its first command fails until its verbs are listed.
const SERVICES = [
  {
    module: 'transfer-orchestrator',
    commandVerbs: ['initiate', 'confirm', 'expire', 'resume', 'apply', 'advance', 'relay', 'open'],
  },
  {
    module: 'ledger-accounts-service',
    protoPackage: 'sagapay.ledger',
    commandVerbs: ['reserve', 'release', 'post', 'expire', 'register'],
  },
];

const EVENT_PARTICIPLES = [
  'Initiated',
  'Reserved',
  'Posted',
  'Blocked',
  'Failed',
  'Cleared',
  'Flagged',
];

const verbsOf = (service) => [...READING_VERBS, ...(service?.commandVerbs ?? [])];

const capitalize = (word) => word[0].toUpperCase() + word.slice(1);

const operationIdStartsWithServiceVerb = (operationId, _options, context) => {
  const service = SERVICES.find(({ module }) => context.document.source.includes(`/${module}/`));
  const verbs = verbsOf(service);
  if (!new RegExp(`^(${verbs.join('|')})[A-Z]`).test(operationId)) {
    return [
      { message: `"${operationId}" must be one of ${verbs.join(', ')}, then what it acts on` },
    ];
  }
  return [];
};

const rpcStartsWithServiceVerb = (file) => {
  const service = SERVICES.find(({ protoPackage }) => file.package.startsWith(`${protoPackage}.`));
  const verbs = verbsOf(service).map(capitalize);
  const startsWithVerb = new RegExp(`^(${verbs.join('|')})[A-Z]`);
  return (file.service ?? []).flatMap(({ name, method = [] }) =>
    method
      .filter((rpc) => !startsWithVerb.test(rpc.name))
      .map((rpc) => ({
        message: `"${name}.${rpc.name}" of ${file.name} must be one of ${verbs.join(', ')}, then what it acts on`,
      })),
  );
};

const eventPayloadIsItsData = (message, _options, context) => {
  const event = context.path.at(-1);
  const data = `#/components/schemas/${event}Data`;
  const parts = message.payload?.allOf ?? [message.payload];
  if (!parts.some((part) => part?.properties?.data?.$ref === data)) {
    return [{ message: `the data of "${event}" must be ${data}` }];
  }
  return [];
};

const protobufDescriptorSet = (document) => Array.isArray(document?.file);
protobufDescriptorSet.displayName = 'protobuf descriptor set';

// Each naming rule runs on one of these formats, so a document of another one would pass unchecked.
const documentIsOfACheckedFormat = (document) => {
  if (![oas3_1, aas3_0, protobufDescriptorSet].some((format) => format(document))) {
    return [{ message: 'the naming rules only cover OpenAPI 3.1 and AsyncAPI 3.0' }];
  }
  return [];
};

// The name and the data of an event are checked on the component.
const channelMessageIsItsComponent = (message, _options, context) => {
  const component = `#/components/messages/${context.path.at(-1)}`;
  if (message.$ref !== component) {
    return [{ message: `the channel message must be a $ref to ${component}` }];
  }
  return [];
};

export default {
  extends: [[oas, 'off']],
  rules: {
    'operation-operationId': true,
    'operation-operationId-unique': true,
    'contract-version': {
      message: '{{error}}',
      severity: 'error',
      given: '$',
      then: { function: documentIsOfACheckedFormat },
    },
    'operation-id-verb': {
      message: '{{error}}',
      severity: 'error',
      formats: [oas3_1],
      given: '$.paths[*][get,put,post,delete,options,head,patch,trace].operationId',
      then: { function: operationIdStartsWithServiceVerb },
    },
    'schema-name-pascal-case': {
      message: 'the schema "{{property}}" must be PascalCase',
      severity: 'error',
      formats: [oas3_1],
      given: '$.components.schemas',
      then: { field: '@key', function: casing, functionOptions: { type: 'pascal' } },
    },
    'rpc-verb': {
      message: '{{error}}',
      severity: 'error',
      formats: [protobufDescriptorSet],
      given: '$.file[*]',
      then: { function: rpcStartsWithServiceVerb },
    },
    'event-name-participle': {
      message: `the event "{{property}}" must end with one of ${EVENT_PARTICIPLES.join(', ')}`,
      severity: 'error',
      formats: [aas3_0],
      given: '$.components.messages',
      then: {
        field: '@key',
        function: pattern,
        functionOptions: { match: `^[A-Z][A-Za-z]*(${EVENT_PARTICIPLES.join('|')})$` },
      },
    },
    'event-message-component': {
      message: '{{error}}',
      severity: 'error',
      formats: [aas3_0],
      resolved: false,
      given: ['$.channels[*].messages[*]', '$.components.channels[*].messages[*]'],
      then: { function: channelMessageIsItsComponent },
    },
    'event-payload-data': {
      message: '{{error}}',
      severity: 'error',
      formats: [aas3_0],
      resolved: false,
      given: '$.components.messages[*]',
      then: { function: eventPayloadIsItsData },
    },
  },
};
