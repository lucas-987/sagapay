import { createServer } from 'node:http';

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

// The same stand-in on a port of this machine, for a script run as its own process.
export const listenFakeRegistry = async (answer = () => undefined) => {
  const calls = [];
  const server = createServer((request, response) => {
    calls.push(`${request.method} ${request.url}`);
    const { status, text } = answer(request.method, request.url) ?? { status: 200, text: defaultAnswer(request.url) };
    request.resume();
    response.writeHead(status).end(text);
  });
  await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
  return { url: `http://127.0.0.1:${server.address().port}`, calls, close: () => server.close() };
};

const defaultAnswer = (path) => {
  if (path.startsWith('/compatibility/')) {
    return '{"is_compatible":true}';
  }
  return path.startsWith('/config/') ? '{"compatibility":"BACKWARD"}' : '{"id":1}';
};
