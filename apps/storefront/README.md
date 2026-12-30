# storefront

The page of the shop. TypeScript with Fastify, made from
[node-app-template](https://github.com/bnidp/node-app-template), which explains the layout and the tasks.

| Route             | Answer                                                                                                                                                          |
| ----------------- | --------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `GET /`           | the products of [catalog](../catalog) and the latest orders of [orders](../orders). 502 when one of them does not answer as it should: a canary has to see that |
| `POST /v1/basket` | the basket with one line per product                                                                                                                            |

`calls` in `deploy/values.yaml` opens the way to both apps and sets `CATALOG_URL` and `ORDERS_URL`. For
`mise run dev` they are on ports 8081 and 8082.
