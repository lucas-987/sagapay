// The calls made to a registry, through the API of Confluent's one, which Apicurio also serves.
const CONTENT_TYPE = 'application/vnd.schemaregistry.v1+json';
// Services are released on their own, in either order: the new schema has to read what the old one
// wrote, and the old one what the new one writes.
const COMPATIBILITY_RULE = 'FULL';
const REQUEST_TIMEOUT_MS = 30_000;

// fetch hides the reason of a failed request, such as a refused connection, behind its own message.
const describeFailure = (error) =>
  [error.message, error.cause?.message || error.cause?.code].filter(Boolean).join(': ');

export const createRegistry = (baseUrl, { fetch = globalThis.fetch, timeoutMs = REQUEST_TIMEOUT_MS } = {}) => {
  const send = async (method, path, body) => {
    const request = `${method} ${baseUrl}${path}`;
    let response;
    let text;
    try {
      response = await fetch(`${baseUrl}${path}`, {
        method,
        headers: { 'Content-Type': CONTENT_TYPE },
        body: JSON.stringify(body),
        signal: AbortSignal.timeout(timeoutMs),
      });
      text = await response.text();
    } catch (error) {
      throw new Error(`${request} got no answer: ${describeFailure(error)}`, { cause: error });
    }
    if (!response.ok) {
      throw new Error(`${request} answered ${response.status}: ${text}`);
    }
    try {
      return JSON.parse(text);
    } catch (error) {
      throw new Error(`${request} answered ${response.status} with no JSON: ${text}`, { cause: error });
    }
  };

  return {
    setCompatibilityRule: async (subject) => {
      await send('PUT', `/config/${subject}`, { compatibility: COMPATIBILITY_RULE });
    },
    // A schema the subject already holds keeps its id, and no version is added.
    register: async (subject, schema) => (await send('POST', `/subjects/${subject}/versions`, { schema })).id,
    getCompatibility: async (subject, schema) => {
      const answer = await send('POST', `/compatibility/subjects/${subject}/versions/latest?verbose=true`, { schema });
      return { isCompatible: answer.is_compatible, reasons: answer.messages ?? [] };
    },
  };
};
