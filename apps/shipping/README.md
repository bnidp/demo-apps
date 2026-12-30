# shipping

Sends parcels. .NET, to be made from [dotnet-app-template](https://github.com/bnidp/dotnet-app-template).
**Not written yet**: here are its values and what it has to do.

| Route | Answer |
|---|---|
| `POST /v1/shipments` | takes `{"order_id": 7}`, answers `{"order_id": 7, "tracking_code": "BN-4F2A"}` |

The tracking code is made of the number and the secret `TRACKING_KEY` (HMAC), so nobody can guess one, and the
same order gets the same code however often it is sent. There is nothing to store.

The secret is `kv/delivery-<env>/shipping`, property `tracking-key`, in OpenBao. It arrives as a file that
`TRACKING_KEY_FILE` names. Only `shop/orders` can connect.

Conformance: `POST /v1/shipments '{"order_id":7}'`.
