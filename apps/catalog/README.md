# catalog

The products of the shop and what they cost. Go, made from
[go-app-template](https://github.com/bnidp/go-app-template), which explains the layout and the tasks.

| Route | Answer |
|---|---|
| `GET /v1/products` | `{"products": [{"id": "tea", "name": "Green tea", "price_cents": 450}]}` |
| `POST /v1/quote` | takes `{"items": [{"product_id": "tea", "quantity": 2}]}`, answers `{"total_cents": 900}` |

The products are the ConfigMap `products` in `deploy/values.yaml`, mounted as a file that `PRODUCTS_FILE` names.
A change of them restarts the pods, and a file with a mistake keeps the new version from starting.
