# orders

What customers ordered. Java with Spring Boot, made from
[java-app-template](https://github.com/bnidp/java-app-template) with its `docs/database.md`, which explain the layout
and the tasks. `mise run test` starts a PostgreSQL in Docker.

| Route | Answer |
|---|---|
| `GET /v1/orders` | `{"orders": [{"id": 7, "product_id": "tea", "quantity": 2, "tracking_code": "BN-4F2A9C01D37E55B8"}]}`: the latest 50 that are on their way, the newest first |
| `POST /v1/orders` | takes `{"product_id": "tea", "quantity": 2}`, answers 201 with `{"id": 7}`. It does not wait for shipping |

A job in the app (`Dispatch`) asks [shipping](../shipping) for the tracking codes, `POST ${SHIPPING_URL}/v1/shipments`,
the oldest order first. At the first that fails it logs a warning and starts with the same one again two seconds later.
So no order is lost while the other team's app is away, and they get on their way in the order of their numbers, which
[notifier](../notifier) relies on.

An order keeps the ID of the trace that it came with, so that a trace goes from `POST /v1/orders` to shipping, also when that
is much later.

Every replica runs the job, also during a canary. An order can therefore be sent twice; shipping answers with the same
code, and the first one is kept. SIGTERM ends the job at once: the next replica goes on where it was.

The orders are in PostgreSQL. `app migrate` runs as a hook before the pods of a release; a migration only adds. The
hook has no `SHIPPING_URL`, so `migrate` does not ask for it.
