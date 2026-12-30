use std::{fs, time::Duration};

use anyhow::{Context, Result};
use tokio::time::sleep;

use crate::{
    config::SendConfig,
    outbox::{self, Notification},
};

const PAUSE: Duration = Duration::from_secs(1);

/// Until the process is told to stop; then call [`flush`].
pub async fn run(config: &SendConfig) -> Result<()> {
    // The sidecar starts before the container that writes.
    fs::create_dir_all(&config.outbox)
        .with_context(|| format!("creating the outbox {:?}", config.outbox))?;
    loop {
        flush(config)?;
        sleep(PAUSE).await;
    }
}

/// Sends what is there. Kubernetes stops a sidecar after the other containers, so nothing comes later.
pub fn flush(config: &SendConfig) -> Result<()> {
    outbox::take_all(&config.outbox, deliver)
        .with_context(|| format!("emptying the outbox {:?}", config.outbox))
}

/// The lab has no mail server: a line in the log is the message.
fn deliver(notification: &Notification) {
    tracing::info!(
        order = notification.order,
        text = notification.text,
        "notification sent"
    );
}
