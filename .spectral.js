/*
 * The names of the contracts (ADR 0033) and the shape of the REST paths (ADR 0034). The rules of
 * each kind of contract are in spectral/; their words are in the naming-vocabulary.yaml files.
 */
import { aas3_0, oas3_1 } from '@stoplight/spectral-formats';
import { oas } from '@stoplight/spectral-rulesets';
import { eventRules } from './spectral/event-rules.js';
import { restRules } from './spectral/rest-rules.js';
import { protobufDescriptorSet, rpcRules } from './spectral/rpc-rules.js';
import { readVocabulary } from './spectral/vocabulary.js';

// Every operation and RPC of a service is refused until the service is listed here.
const vocabulary = readVocabulary([
  { module: 'transfer-orchestrator' },
  { module: 'ledger-accounts-service', protoPackage: 'sagapay.ledger' },
  { module: 'fraud-detection-service' },
]);

// Each naming rule runs on one of these formats, so a document of another one would pass unchecked.
const listContractVersionViolations = (document) => {
  if (![oas3_1, aas3_0, protobufDescriptorSet].some((format) => format(document))) {
    return [{ message: 'the naming rules only cover OpenAPI 3.1 and AsyncAPI 3.0' }];
  }
  return [];
};

export default {
  extends: [[oas, 'off']],
  rules: {
    'contract-version': {
      message: '{{error}}',
      severity: 'error',
      given: '$',
      then: { function: listContractVersionViolations },
    },
    ...restRules(vocabulary),
    ...rpcRules(vocabulary),
    ...eventRules(vocabulary),
  },
};
