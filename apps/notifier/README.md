# notifier

Tells customers that their order is on its way. A worker in Rust, made from
[rust-app-template](https://github.com/bnidp/rust-app-template), which explains the layout and the tasks; the HTTP
part of the template is gone.

| Container | Does |
|---|---|
| `app` | asks [orders](../orders), an app of the other team, every ten seconds and writes a notification for each new order to `/tmp/outbox` |
| `sender` | a sidecar with the same image: sends what is there. The lab has no mail server, so a line in the log is the message |

After a restart it starts with the newest order: nobody hears of an order twice, and nobody of one made while it
was away.
