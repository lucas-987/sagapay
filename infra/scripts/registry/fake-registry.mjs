// Stands for the Confluent-compatible API of a registry in the tests: it records each call and
// answers what the test says, or what a registry answers to a request it accepts.
export const createFakeRegistry = (answer = () => undefined) => {
  const calls = [];
  const fetch = async (url, { method, body }) => {
    const path = url.replace('http://registry/api', '');
    calls.push({ method, path, body: body === undefined ? undefined : JSON.parse(body) });
    const { status, text } = answer(method, path) ?? { status: 200, text: defaultAnswer(path) };
    return new Response(text, { status });
  };
  return { fetch, calls };
};

  const calls = [];
    calls.push(`${request.method} ${request.url}`);
const defaultAnswer = (path) => {
  if (path.startsWith('/compatibility/')) {
    return '{"is_compatible":true}';
  }
  return path.startsWith('/config/') ? '{"compatibility":"BACKWARD"}' : '{"id":1}';
};
