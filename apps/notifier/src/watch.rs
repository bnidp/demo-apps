use std::{fs, time::Duration};

use anyhow::{Context, Result};
use reqwest::{Client, Response, Url};
use serde::Deserialize;
use tokio::time::{MissedTickBehavior, interval};

use crate::{
    config::WatchConfig,
    outbox::{self, Notification},
    traces::Call,
};

const REQUEST_TIMEOUT: Duration = Duration::from_secs(5);

#[derive(Debug, Deserialize)]
pub struct Order {
    pub id: u64,
    pub tracking_code: String,
}

#[derive(Deserialize)]
struct Orders {
    orders: Vec<Order>,
}

/// Until the process is told to stop. When the orders do not answer it tries again: they are another team's.
pub async fn run(config: &WatchConfig) -> Result<()> {
    fs::create_dir_all(&config.outbox)
        .with_context(|| format!("creating the outbox {:?}", config.outbox))?;
    let client = Client::builder()
        .timeout(REQUEST_TIMEOUT)
        .build()
        .context("building the HTTP client")?;
    let url = Url::parse(&format!("{}/v1/orders", config.orders_url))
        .with_context(|| format!("ORDERS_URL={:?}", config.orders_url))?;
    let mut ticks = interval(config.poll_interval);
    ticks.set_missed_tick_behavior(MissedTickBehavior::Delay);
    let mut newest = None;
    loop {
        ticks.tick().await;
        let call = Call::get(url.host_str().unwrap_or_default(), url.path());
        match fetch(&client, &url, &call).await {
            Ok(orders) => {
                for notification in announce(&orders, newest) {
                    outbox::put(&config.outbox, &notification).context("writing to the outbox")?;
                }
                newest = newest_of(&orders, newest);
                tracing::debug!(orders = orders.len(), newest, "asked for orders");
            }
            Err(e) => tracing::warn!(trace_id = call.trace_id(), "{e:#}"),
        }
    }
}

async fn fetch(client: &Client, url: &Url, call: &Call) -> Result<Vec<Order>> {
    let sent = client.get(url.clone()).headers(call.headers()).send().await;
    let answer = sent
        .inspect(|answer| call.answered(answer.status()))
        .and_then(Response::error_for_status)
        .inspect_err(|e| call.failed(e))?;
    let orders: Orders = answer
        .json()
        .await
        .with_context(|| format!("reading the orders of {url}"))?;
    Ok(orders.orders)
}

/// What to send, the oldest first. Nothing after the first answer: a restart must not tell everybody again.
pub fn announce(orders: &[Order], newest: Option<u64>) -> Vec<Notification> {
    let Some(newest) = newest else {
        return Vec::new();
    };
    let mut new: Vec<_> = orders.iter().filter(|o| o.id > newest).collect();
    new.sort_by_key(|o| o.id);
    new.into_iter()
        .map(|o| Notification {
            order: o.id,
            text: format!("Order {} is on its way: {}", o.id, o.tracking_code),
        })
        .collect()
}

/// 0 when there is no order yet, so that the first one is announced.
pub fn newest_of(orders: &[Order], before: Option<u64>) -> Option<u64> {
    let newest = orders.iter().map(|o| o.id).max().unwrap_or(0);
    Some(before.unwrap_or(0).max(newest))
}
