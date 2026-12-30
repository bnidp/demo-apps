import assert from 'node:assert/strict';
import { test } from 'node:test';
import { createServer, type Server } from 'node:http';
import type { AddressInfo } from 'node:net';
import { setTimeout as sleep } from 'node:timers/promises';

import type { FastifyInstance, InjectOptions } from 'fastify';

import { newApp } from '../src/app.ts';
import { newLogger } from '../src/log.ts';
import { newMetrics, type Metrics } from '../src/metrics.ts';

interface TestApp {
  readonly app: FastifyInstance;
  readonly metrics: Metrics;
  readonly lines: string[];
}

const NOWHERE = 'http://127.0.0.1:1';

function testApp(isReady: () => boolean, url: string): TestApp {
  const lines: string[] = [];
  const logger = newLogger('info', { write: (line) => lines.push(line) });
  const metrics = newMetrics();
  return {
    app: newApp({
      logger,
      metrics,
      requestTimeoutMs: 100,
      addresses: { catalogUrl: url, ordersUrl: url },
      isReady,
    }),
    metrics,
    lines,
  };
}

const post = (payload: string): InjectOptions => ({
  method: 'POST',
  url: '/v1/basket',
  headers: { 'content-type': 'application/json' },
  payload,
});

test('health and readiness', async () => {
  let ready = true;
  const { app } = testApp(() => ready, NOWHERE);
  assert.equal((await app.inject('/readyz')).statusCode, 200);
  assert.notEqual((await app.inject('/healthz')).headers.connection, 'close');
  ready = false;
  for (const [path, status] of [
    ['/readyz', 503],
    ['/healthz', 200],
    ['/no-such-route', 404],
  ] as const) {
    const answer = await app.inject(path);
    assert.deepEqual([answer.statusCode, answer.headers.connection], [status, 'close'], path);
  }
});

test('a basket has one line per product', async () => {
  const { app } = testApp(() => true, NOWHERE);
  const line = '{"product_id":"tea","quantity":2}';
  assert.deepEqual((await app.inject(post(`{"items":[${line},${line}]}`))).json(), {
    items: [{ product_id: 'tea', quantity: 4 }],
  });
  for (const [payload, status] of [
    ['{"', 400],
    ['{"items":[{"product_id":"tea","quantity":0}]}', 400],
    ['{"items":[],"more":1}', 400],
    [`{"items":"${'a'.repeat(1024 * 1024)}"}`, 413],
  ] as const) {
    assert.equal((await app.inject(post(payload))).statusCode, status, payload.slice(0, 40));
  }
});

/** Stands in for the catalog and for the orders. */
async function neighbour(
  answers: Readonly<Record<string, string>>,
): Promise<{ server: Server; url: string }> {
  const server = createServer((request, response) => {
    const answer = answers[request.url ?? ''];
    response.writeHead(answer === undefined ? 500 : 200).end(answer);
  });
  await new Promise<void>((resolve) => {
    server.listen(0, '127.0.0.1', resolve);
  });
  return { server, url: `http://127.0.0.1:${String((server.address() as AddressInfo).port)}` };
}

test('the page shows what the catalog and the orders say', async (t) => {
  const products = '{"products":[{"id":"tea","name":"<Green> tea","price_cents":450}]}';
  const orders = '{"orders":[{"id":7,"product_id":"tea","quantity":2,"tracking_code":"T-1"}]}';
  const { server, url } = await neighbour({ '/v1/products': products, '/v1/orders': orders });
  t.after(() => server.close());
  const answer = await testApp(() => true, url).app.inject('/');
  assert.equal(answer.statusCode, 200);
  assert.ok(answer.body.includes('<td>&lt;Green&gt; tea</td><td>4.50 EUR</td>'), answer.body);
  assert.ok(answer.body.includes('<td>7</td><td>&lt;Green&gt; tea</td><td>2</td><td>T-1</td>'), answer.body);
});

test('a neighbour that is away or wrong is a 502, and the client is not told which', async (t) => {
  const { server, url } = await neighbour({
    '/v1/products': '{"products":[]}',
    '/v1/orders': '{"orders":[{}]}',
  });
  t.after(() => server.close());
  for (const address of [NOWHERE, url]) {
    const answer = await testApp(() => true, address).app.inject('/');
    assert.deepEqual([answer.statusCode, answer.json()], [502, { error: 'internal error' }]);
  }
});

/** Over a real socket. An answer is counted and logged once it is sent, so look only after `close`. */
async function served(app: FastifyInstance, send: (address: string) => Promise<void>): Promise<void> {
  const address = await app.listen({ port: 0, host: '127.0.0.1' });
  await send(address);
  await app.close();
}

test('every answer is counted, by route template', async () => {
  const { app, metrics } = testApp(() => true, NOWHERE);
  app.get('/things/:id', () => ({}));
  app.get('/slow', async () => {
    await sleep(300);
    return {};
  });
  app.get('/broken', () => {
    throw new Error('the reason');
  });

  await served(app, async (address) => {
    for (const path of ['/things/1', '/things/2', '/no-such-route']) {
      await fetch(address + path);
    }
    assert.equal((await fetch(`${address}/slow`)).status, 503);
    assert.deepEqual(await (await fetch(`${address}/broken`)).json(), { error: 'internal error' });
    // A client that does not wait for the answer is no error of the app.
    await assert.rejects(fetch(`${address}/slow`, { signal: AbortSignal.timeout(30) }));
  });

  const text = await metrics.registry.metrics();
  for (const sample of [
    'http_requests_total{method="GET",route="/things/:id",status="200"} 2',
    'http_requests_total{method="GET",route="unmatched",status="404"} 1',
    'http_requests_total{method="GET",route="/slow",status="503"} 1',
    'http_requests_total{method="GET",route="/broken",status="500"} 1',
    'http_request_duration_seconds_count{method="GET",route="/broken",status="500"} 1',
  ]) {
    assert.ok(text.includes(sample), sample);
  }
  assert.ok(!text.includes('no-such-route'));
});

test('a request is logged with its ID and without its query', async () => {
  const { app, lines } = testApp(() => true, NOWHERE);
  await served(app, async (address) => {
    await fetch(`${address}/v1/basket?token=hidden`, {
      method: 'POST',
      headers: { 'content-type': 'application/json', 'x-request-id': 'id-1' },
      body: '{"items":[]}',
    });
  });
  const requests = lines
    .map((line) => JSON.parse(line) as Readonly<Record<string, unknown>>)
    .filter((line) => line['message'] === 'request');
  assert.equal(requests.length, 1);
  const line = requests[0] ?? {};
  assert.deepEqual(
    [line['level'], line['request_id'], line['route'], line['status'], typeof line['timestamp']],
    ['INFO', 'id-1', '/v1/basket', 200, 'string'],
  );
  assert.ok(!lines.join('').includes('hidden'));
});
