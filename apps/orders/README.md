# orders

What customers ordered. Java, to be made from [java-app-template](https://github.com/bnidp/java-app-template).
**Not written yet**: here are its values and what it has to do.

| Route | Answer |
|---|---|
| `GET /v1/orders` | `{"orders": [{"id": 7, "product_id": "tea", "quantity": 2, "tracking_code": "BN-4F2A"}]}`: the latest 50 that are on their way, the newest first |
| `POST /v1/orders` | takes `{"product_id": "tea", "quantity": 2}`, answers 201 with the `id`. It does not wait for shipping |

A job in the app asks [shipping](../shipping) for the tracking codes, `POST ${SHIPPING_URL}/v1/shipments`, the oldest
order first, and stops at the first that fails. So no order is lost while the other team's app is away, and they
get on their way in the order of their numbers, which [notifier](../notifier) relies on.

The orders are in PostgreSQL. `app migrate` runs as a hook before the pods of a release; a migration only adds. The
hook has no `SHIPPING_URL`, so `migrate` must not ask for it.

Conformance: `POST /v1/orders '{"product_id":"tea","quantity":2}'`, with the database of the test and without shipping.
