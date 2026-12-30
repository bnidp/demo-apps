# shipping

Sends parcels. C# with ASP.NET Core, made from
[dotnet-app-template](https://github.com/bnidp/dotnet-app-template), which explains the layout and the tasks.

| Route | Answer |
|---|---|
| `POST /v1/shipments` | takes `{"order_id": 7}`, answers `{"order_id": 7, "tracking_code": "BN-4F2A9C01D37E55B8"}` |

The tracking code is made of the number and the secret `TRACKING_KEY` (HMAC), so nobody can guess one, and the
same order gets the same code however often it is sent. There is nothing to store. With another key an order that is
sent again would get another code.

The secret is `kv/delivery-<env>/shipping`, property `tracking-key`, in OpenBao. It arrives as a file that
`TRACKING_KEY_FILE` names. Only `shop/orders` can connect.
