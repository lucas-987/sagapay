/*
 * The names of the contracts (ADR 0033) and the shape of the REST paths (ADR 0034). buf.yaml holds
 * the protobuf rules buf knows; the verb of an RPC is checked here, on the descriptor set buf
 * builds, so that a service's verbs are written once for its REST operations and its RPCs. The
 * business terms are read from the vocabulary file of each service, from the root of the repository.
 */
import { aas3_0, oas3_1 } from '@stoplight/spectral-formats';
import { casing, falsy, pattern } from '@stoplight/spectral-functions';
import { oas } from '@stoplight/spectral-rulesets';
import { parseWithPointers } from '@stoplight/yaml';
import { readFileSync } from 'node:fs';

const READING_VERBS = ['get', 'find', 'list', 'lookup', 'compute'];

// Every operation and RPC of a service is refused until the service is listed here.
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
  { module: 'fraud-detection-service', commandVerbs: [] },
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

// Throws on a file it cannot use, so that the lint stops instead of judging names without it.
const readTerms = (module) => {
  const file = `${module}/naming-vocabulary.yaml`;
  const { data, diagnostics } = parseWithPointers(readFileSync(file, 'utf8'));
  const terms = data?.terms;
  const isPascalCase = (term) => typeof term === 'string' && /^([A-Z][a-z]+)+$/.test(term);
  if (diagnostics.length || !Array.isArray(terms) || !terms.length || !terms.every(isPascalCase)) {
    throw new Error(`${file} must hold "terms: [...]", a list of PascalCase nouns`);
  }
  return terms;
};

const VOCABULARIES = new Map(SERVICES.map(({ module }) => [module, readTerms(module)]));

// An event can relay a fact another service owns, so its term may come from any vocabulary.
const ALL_TERMS = [...VOCABULARIES.values()].flat();

const wordsOf = (name) => name.match(/[A-Z]+(?![a-z])|[A-Z]?[a-z]+|\d+/g) ?? [];

const pluralOf = (term) => (/[^aeiou]y$/.test(term) ? `${term.slice(0, -1)}ies` : `${term}s`);

const isTerm = (word, terms) => terms.some((term) => word === term || word === pluralOf(term));

// The object is what follows the verb; a term is matched on whole words of it.
const actsOnATermOf = (name, service) => {
  const terms = VOCABULARIES.get(service?.module) ?? [];
  const object = wordsOf(name).slice(1);
  return object.some((_, start) =>
    object
      .slice(start)
      .some((_, more) => isTerm(object.slice(start, start + more + 1).join(''), terms)),
  );
};

const verbsOf = (service) => [...READING_VERBS, ...(service?.commandVerbs ?? [])];

const capitalize = (word) => word[0].toUpperCase() + word.slice(1);

const serviceOfDocument = (context) =>
  SERVICES.find(({ module }) => context.document.source.includes(`/${module}/`));

const serviceOfPackage = (protoPackage) =>
  SERVICES.find((service) => protoPackage.startsWith(`${service.protoPackage}.`));

const listOperationIdVerbViolations = (operationId, _options, context) => {
  const service = serviceOfDocument(context);
  const verbs = verbsOf(service);
  if (!new RegExp(`^(${verbs.join('|')})[A-Z]`).test(operationId)) {
    return [
      { message: `"${operationId}" must be one of ${verbs.join(', ')}, then what it acts on` },
    ];
  }
  return [];
};

const listRpcVerbViolations = (file) => {
  const service = serviceOfPackage(file.package);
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

const listOperationIdTermViolations = (operationId, _options, context) => {
  if (!actsOnATermOf(operationId, serviceOfDocument(context))) {
    return [{ message: `"${operationId}" must act on a business term of its service` }];
  }
  return [];
};

const listRpcTermViolations = (file) =>
  (file.service ?? []).flatMap(({ name, method = [] }) =>
    method
      .filter((rpc) => !actsOnATermOf(rpc.name, serviceOfPackage(file.package)))
      .map((rpc) => ({
        message: `"${name}.${rpc.name}" of ${file.name} must act on a business term of its service`,
      })),
  );

const KEBAB_CASE_SEGMENT = /^([a-z][a-z0-9]*(-[a-z0-9]+)*|\{[a-z][A-Za-z0-9]*\})$/;

const CUSTOM_METHOD_VERB = /^[a-z][A-Za-z0-9]*$/;

const METHODS_OUTSIDE_A_CUSTOM_METHOD = ['put', 'delete', 'patch', 'head', 'options', 'trace'];

// A verb is recognised by the service's own list: nothing else tells it from a noun.
const listSegmentViolations = (segment, verbs) => {
  if (!KEBAB_CASE_SEGMENT.test(segment)) {
    return [`the segment "${segment}" must be lowercase kebab-case or a {parameter}`];
  }
  const [firstWord] = segment.split('-');
  if (verbs.includes(firstWord)) {
    return [`"${firstWord}" is a verb: an action is written after a colon, not as a segment`];
  }
  return [];
};

const listPathShapeViolations = (pathItem, _options, context) => {
  const path = context.path.at(-1);
  const [root, version, ...segments] = path.split('/');
  if (root !== '' || !/^v[1-9]\d*$/.test(version) || !segments.length) {
    return [{ message: `"${path}" must be a major version then a resource, as in /v1/transfers` }];
  }
  const [resource, ...customMethod] = segments.at(-1).split(':');
  const verbs = verbsOf(serviceOfDocument(context));
  const violations = [...segments.slice(0, -1), resource].flatMap((segment) =>
    listSegmentViolations(segment, verbs),
  );
  if (customMethod.length) {
    if (!CUSTOM_METHOD_VERB.test(customMethod.join(':'))) {
      violations.push('a custom method is one colon and a camelCase verb');
    }
    violations.push(
      ...METHODS_OUTSIDE_A_CUSTOM_METHOD.filter((method) => method in pathItem).map(
        (method) => `a custom method takes GET or POST, not ${method.toUpperCase()}`,
      ),
    );
  }
  return violations.map((violation) => ({ message: `"${path}": ${violation}` }));
};

const listEventTermViolations = (event) => {
  if (!isTerm(wordsOf(event).slice(0, -1).join(''), ALL_TERMS)) {
    return [{ message: `the event "${event}" must be a business term and a participle` }];
  }
  return [];
};

const listEventPayloadViolations = (message, _options, context) => {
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
const listContractVersionViolations = (document) => {
  if (![oas3_1, aas3_0, protobufDescriptorSet].some((format) => format(document))) {
    return [{ message: 'the naming rules only cover OpenAPI 3.1 and AsyncAPI 3.0' }];
  }
  return [];
};

// The name and the data of an event are checked on the component.
const listChannelMessageViolations = (message, _options, context) => {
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
      then: { function: listContractVersionViolations },
    },
    // The operationId rules read the paths only, so an operation declared elsewhere is refused.
    'operation-outside-paths': {
      message: 'the naming rules only read the operations declared directly under paths',
      severity: 'error',
      formats: [oas3_1],
      given: [
        '$.webhooks',
        '$.components.pathItems',
        '$.components.callbacks',
        '$.paths[*][*].callbacks',
      ],
      then: { function: falsy },
    },
    'path-shape': {
      message: '{{error}}',
      severity: 'error',
      formats: [oas3_1],
      given: '$.paths[*]',
      then: { function: listPathShapeViolations },
    },
    'operation-id-verb': {
      message: '{{error}}',
      severity: 'error',
      formats: [oas3_1],
      given: '$.paths[*][get,put,post,delete,options,head,patch,trace].operationId',
      then: { function: listOperationIdVerbViolations },
    },
    'operation-id-term': {
      message: '{{error}}',
      severity: 'error',
      formats: [oas3_1],
      given: '$.paths[*][get,put,post,delete,options,head,patch,trace].operationId',
      then: { function: listOperationIdTermViolations },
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
      then: { function: listRpcVerbViolations },
    },
    'rpc-term': {
      message: '{{error}}',
      severity: 'error',
      formats: [protobufDescriptorSet],
      given: '$.file[*]',
      then: { function: listRpcTermViolations },
    },
    'event-name-term': {
      message: '{{error}}',
      severity: 'error',
      formats: [aas3_0],
      given: '$.components.messages',
      then: { field: '@key', function: listEventTermViolations },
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
      then: { function: listChannelMessageViolations },
    },
    'event-payload-data': {
      message: '{{error}}',
      severity: 'error',
      formats: [aas3_0],
      resolved: false,
      given: '$.components.messages[*]',
      then: { function: listEventPayloadViolations },
    },
  },
};
