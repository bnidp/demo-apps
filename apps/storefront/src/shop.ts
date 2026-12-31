/** What the page shows, from the apps that have it. */

import type { Context } from '@opentelemetry/api';

import { tracedFetch } from './traces.ts';

export interface Product {
  readonly id: string;
  readonly name: string;
  readonly price_cents: number;
}

export interface Order {
  readonly id: number;
  readonly product_id: string;
  readonly quantity: number;
  readonly tracking_code: string;
}

export interface Shop {
  readonly products: readonly Product[];
  readonly orders: readonly Order[];
}

export interface Addresses {
  readonly catalogUrl: string;
  readonly ordersUrl: string;
}

/** Another app did not answer as it should. A 502, so that a canary that cannot reach one is aborted. */
export class UpstreamError extends Error {
  override readonly name = 'UpstreamError';
  readonly statusCode = 502;
}

/** The request that a call is made for. Its IDs go along, so that the logs and the trace of all apps show the same one. */
interface Cause {
  readonly requestId: string;
  readonly trace: Context;
  readonly signal: AbortSignal;
}

export async function fetchShop(addresses: Addresses, cause: Cause): Promise<Shop> {
  const [products, orders] = await Promise.all([
    fetchList(`${addresses.catalogUrl}/v1/products`, 'products', isProduct, cause),
    fetchList(`${addresses.ordersUrl}/v1/orders`, 'orders', isOrder, cause),
  ]);
  return { products, orders };
}

async function fetchList<T>(
  url: string,
  key: string,
  isEntry: (value: unknown) => value is T,
  cause: Cause,
): Promise<readonly T[]> {
  const answer = await fetchJson(url, cause);
  const list = hasFields(answer) ? answer[key] : undefined;
  if (!Array.isArray(list) || !list.every(isEntry)) {
    throw new UpstreamError(`GET ${url}: the answer has no list '${key}' of the expected shape`);
  }
  return list;
}

async function fetchJson(url: string, { requestId, trace, signal }: Cause): Promise<unknown> {
  let response: Response;
  try {
    response = await tracedFetch(trace, url, { 'x-request-id': requestId }, signal);
  } catch (cause) {
    throw new UpstreamError(`GET ${url}: no answer`, { cause });
  }
  const body = await response.text();
  if (!response.ok) {
    throw new UpstreamError(`GET ${url}: ${String(response.status)} ${body.slice(0, 200)}`);
  }
  try {
    return JSON.parse(body);
  } catch (cause) {
    throw new UpstreamError(`GET ${url}: the answer is not JSON`, { cause });
  }
}

const hasFields = (value: unknown): value is Readonly<Record<string, unknown>> =>
  typeof value === 'object' && value !== null;

const isProduct = (value: unknown): value is Product =>
  hasFields(value) &&
  typeof value['id'] === 'string' &&
  typeof value['name'] === 'string' &&
  typeof value['price_cents'] === 'number';

const isOrder = (value: unknown): value is Order =>
  hasFields(value) &&
  typeof value['id'] === 'number' &&
  typeof value['product_id'] === 'string' &&
  typeof value['quantity'] === 'number' &&
  typeof value['tracking_code'] === 'string';
