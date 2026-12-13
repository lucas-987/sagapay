/*
 * The names of the RPCs (ADR 0033), checked on the descriptor set buf builds, so that the verbs of
 * a service are written once for its REST operations and its RPCs. buf.yaml holds the protobuf
 * rules buf knows.
 */
export const protobufDescriptorSet = (document) => Array.isArray(document?.file);
protobufDescriptorSet.displayName = 'protobuf descriptor set';

const capitalize = (word) => word[0].toUpperCase() + word.slice(1);

export const rpcRules = (vocabulary) => {
  const listRpcVerbViolations = (file) => {
    const service = vocabulary.serviceOfPackage(file.package);
    const verbs = vocabulary.verbsOf(service).map(capitalize);
    const startsWithVerb = new RegExp(`^(${verbs.join('|')})[A-Z]`);
    return (file.service ?? []).flatMap(({ name, method = [] }) =>
      method
        .filter((rpc) => !startsWithVerb.test(rpc.name))
        .map((rpc) => ({
          message: `"${name}.${rpc.name}" of ${file.name} must be one of ${verbs.join(', ')}, then what it acts on`,
        })),
    );
  };

  const listRpcTermViolations = (file) => {
    const service = vocabulary.serviceOfPackage(file.package);
    return (file.service ?? []).flatMap(({ name, method = [] }) =>
      method
        .filter((rpc) => !vocabulary.actsOnATermOf(rpc.name, service))
        .map((rpc) => ({
          message: `"${name}.${rpc.name}" of ${file.name} must act on a business term of its service`,
        })),
    );
  };

  return {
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
  };
};
