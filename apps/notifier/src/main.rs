use std::process::ExitCode;

use anyhow::{Context, Result, bail};
use service::{
    config::{SendConfig, WatchConfig, environment},
    send, traces, watch,
};
use tokio::signal::{self, unix::SignalKind};
use tracing::{
    Subscriber,
    subscriber::{set_global_default, with_default},
};
use tracing_subscriber::{EnvFilter, fmt};

#[tokio::main]
async fn main() -> ExitCode {
    let Err(e) = run().await else {
        return ExitCode::SUCCESS;
    };
    // Whatever LOG_LEVEL is, or when it is what is wrong.
    with_default(logs(EnvFilter::new("error")), || {
        tracing::error!("{e:#}");
    });
    ExitCode::FAILURE
}

/// JSON lines on stdout, with `timestamp`, `level` and `message` at the top.
fn logs(filter: EnvFilter) -> impl Subscriber + Send + Sync {
    fmt()
        .json()
        .with_env_filter(filter)
        .flatten_event(true)
        .with_span_list(false)
        .finish()
}

/// Without an argument the container `app`, with `send` the sidecar.
async fn run() -> Result<()> {
    let args: Vec<String> = std::env::args().skip(1).collect();
    match args.iter().map(String::as_str).collect::<Vec<_>>()[..] {
        [] => {
            let config = WatchConfig::read(environment).context("reading the configuration")?;
            log_from(&config.log_level)?;
            let spans = traces::start(environment("OTEL_EXPORTER_OTLP_ENDPOINT"));
            let result = until_stopped(watch::run(&config)).await;
            if let Some(spans) = spans {
                traces::stop(&spans);
            }
            result
        }
        ["send"] => {
            let config = SendConfig::read(environment).context("reading the configuration")?;
            log_from(&config.log_level)?;
            until_stopped(send::run(&config)).await?;
            send::flush(&config)
        }
        _ => bail!("unknown arguments {args:?}; usage: app [send]"),
    }
}

fn log_from(level: &str) -> Result<()> {
    // Its lines about lost spans have no message. The exporter writes one for every failure.
    let filter = EnvFilter::try_new(format!("{level},opentelemetry_sdk=off"))
        .with_context(|| format!("LOG_LEVEL={level:?}"))?;
    set_global_default(logs(filter)).context("installing the logger")
}

/// Runs `work`, which ends only with an error, until SIGTERM.
async fn until_stopped(work: impl Future<Output = Result<()>>) -> Result<()> {
    let mut sigterm =
        signal::unix::signal(SignalKind::terminate()).context("installing the SIGTERM handler")?;
    tracing::info!("started");
    tokio::select! {
        result = work => result,
        _ = sigterm.recv() => {
            tracing::info!("stopping");
            Ok(())
        }
        result = signal::ctrl_c() => result.context("waiting for Ctrl-C"),
    }
}
