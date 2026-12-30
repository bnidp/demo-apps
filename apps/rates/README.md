# rates

What a price is in another currency. Python with FastAPI, made from
[python-app-template](https://github.com/bnidp/python-app-template), which explains the layout and the tasks.

| Route | Answer |
|---|---|
| `POST /v1/convert` | takes a price in euros and a currency, `{"cents": 450, "currency": "USD"}`, answers `{"cents": 480, "currency": "USD"}`. 422 for a currency without a rate, 502 when the rates cannot be had |

Cents are hundredths, also of a currency that has none, such as the yen.

The rates are those of the European Central Bank, from `RATES_URL`, kept for an hour. Older ones are not used:
when there are no new ones, the answer is a 502 and the log says why. `internet` in `deploy/values.yaml` opens this
one host.
