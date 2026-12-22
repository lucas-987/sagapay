/*
 * The names of a REST contract (ADR 0033) and the shape of its paths (ADR 0034).
 */
import { oas3_1 } from '@stoplight/spectral-formats';
import { casing, falsy } from '@stoplight/spectral-functions';

const KEBAB_CASE_SEGMENT = /^([a-z][a-z0-9]*(-[a-z0-9]+)*|\{[a-z][A-Za-z0-9]*\})$/;

const CUSTOM_METHOD_VERB = /^[a-z][A-Za-z0-9]*$/;

const METHODS_OUTSIDE_A_CUSTOM_METHOD = ['put', 'delete', 'patch', 'head', 'options', 'trace'];

export const restRules = (vocabulary) => {
  const listOperationIdVerbViolations = (operationId, _options, context) => {
    const verbs = vocabulary.verbsOf(vocabulary.serviceOfDocument(context.document.source));
    if (!new RegExp(`^(${verbs.join('|')})[A-Z]`).test(operationId)) {
      return [
        { message: `"${operationId}" must be one of ${verbs.join(', ')}, then what it acts on` },
      ];
    }
    return [];
  };

  const listOperationIdTermViolations = (operationId, _options, context) => {
    const service = vocabulary.serviceOfDocument(context.document.source);
    if (!vocabulary.actsOnATermOf(operationId, service)) {
      return [{ message: `"${operationId}" must act on a business term of its service` }];
    }
    return [];
  };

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
      return [
        { message: `"${path}" must be a major version then a resource, as in /v1/transfers` },
      ];
    }
    const [resource, ...customMethod] = segments.at(-1).split(':');
    const verbs = vocabulary.verbsOf(vocabulary.serviceOfDocument(context.document.source));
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

  return {
    'operation-operationId': true,
    'operation-operationId-unique': true,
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
  };
};
