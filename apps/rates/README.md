# rates

What a price is in another currency. Python, to be made from
[python-app-template](https://github.com/bnidp/python-app-template). **Not written yet**: here are its values and
what it has to do.

| Route | Answer |
|---|---|
| `POST /v1/convert` | takes `{"cents": 450, "currency": "USD"}`, answers `{"cents": 480, "currency": "USD"}`. 502 when the rates cannot be had |

The rates are those of the European Central Bank, from `RATES_URL`, kept for an hour. `internet` in
`deploy/values.yaml` opens this one host.

Conformance: `POST /v1/convert '{"cents":450,"currency":"EUR"}'`: euros need no rate, and the test has no internet.
