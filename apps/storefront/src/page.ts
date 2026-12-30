import type { Shop } from './shop.ts';

const ENTITIES: Readonly<Record<string, string>> = {
  '&': '&amp;',
  '<': '&lt;',
  '>': '&gt;',
  '"': '&quot;',
  "'": '&#39;',
};

const escape = (text: string): string => text.replace(/[&<>"']/g, (character) => ENTITIES[character] ?? '');

const row = (cells: readonly string[]): string =>
  `<tr>${cells.map((cell) => `<td>${escape(cell)}</td>`).join('')}</tr>`;

/** The whole page; everything that comes from another app is escaped. */
export function page({ products, orders }: Shop): string {
  const names = new Map(products.map(({ id, name }) => [id, name]));
  const goods = products.map(({ name, price_cents }) => row([name, `${(price_cents / 100).toFixed(2)} EUR`]));
  const sold = orders.map(({ id, product_id, quantity, tracking_code }) =>
    row([String(id), names.get(product_id) ?? product_id, String(quantity), tracking_code]),
  );
  return `<!doctype html>
<html lang="en">
<title>Shop</title>
<h1>Shop</h1>
<h2>Products</h2>
<table><tr><th>Product<th>Price</tr>${goods.join('')}</table>
<h2>Latest orders</h2>
<table><tr><th>Order<th>Product<th>Quantity<th>Tracking</tr>${sold.join('')}</table>
</html>
`;
}
