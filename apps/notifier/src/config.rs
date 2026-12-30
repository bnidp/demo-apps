//! Settings from environment variables. Every one is required: a missing or malformed value stops
//! the start-up with the name of the variable, it is never replaced by a default. The values are in
//! `deploy/values.yaml` for the cluster and in the `dev` task of `mise.toml` for a laptop.
//!
//! Any of them can come from a file instead: `<NAME>_FILE` names it. Use that for secrets, and never
//! put a secret into an error.

use std::{fmt::Display, fs, path::PathBuf, str::FromStr, time::Duration};

/// Of the container `app`, which watches the orders.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct WatchConfig {
    /// A `tracing` filter directive, e.g. `info`.
    pub log_level: String,
    /// The platform sets it, because of `calls` in `deploy/values.yaml`.
    pub orders_url: String,
    pub poll_interval: Duration,
    /// Where the notifications wait to be sent.
    pub outbox: PathBuf,
}

/// Of the sidecar `sender`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SendConfig {
    pub log_level: String,
    pub outbox: PathBuf,
}

#[derive(Debug, thiserror::Error, PartialEq, Eq)]
pub enum ConfigError {
    #[error("environment variable {name} is not set, and neither is {name}_FILE")]
    Missing { name: &'static str },
    #[error("both {name} and {name}_FILE are set")]
    Ambiguous { name: &'static str },
    #[error("cannot read {path:?}, which {name}_FILE names: {reason}")]
    File {
        name: &'static str,
        path: String,
        reason: String,
    },
    #[error("environment variable {name}={value:?} is invalid: {reason}")]
    Invalid {
        name: &'static str,
        value: String,
        reason: String,
    },
}

/// The environment of the process; tests pass a map instead.
pub fn environment(name: &str) -> Option<String> {
    std::env::var(name).ok()
}

impl WatchConfig {
    pub fn read(get: impl Fn(&str) -> Option<String>) -> Result<Self, ConfigError> {
        Ok(Self {
            log_level: require(&get, "LOG_LEVEL")?,
            orders_url: require(&get, "ORDERS_URL")?,
            poll_interval: Duration::from_secs(parse(&get, "POLL_INTERVAL_SECS")?),
            outbox: require(&get, "OUTBOX_DIR")?.into(),
        })
    }
}

impl SendConfig {
    pub fn read(get: impl Fn(&str) -> Option<String>) -> Result<Self, ConfigError> {
        Ok(Self {
            log_level: require(&get, "LOG_LEVEL")?,
            outbox: require(&get, "OUTBOX_DIR")?.into(),
        })
    }
}

fn require(
    get: &impl Fn(&str) -> Option<String>,
    name: &'static str,
) -> Result<String, ConfigError> {
    match (get(name), get(&format!("{name}_FILE"))) {
        (Some(value), None) => Ok(value),
        (None, Some(path)) => match fs::read_to_string(&path) {
            Ok(content) => Ok(content.trim_end_matches(['\r', '\n']).to_owned()),
            Err(e) => Err(ConfigError::File {
                name,
                path,
                reason: e.to_string(),
            }),
        },
        (None, None) => Err(ConfigError::Missing { name }),
        (Some(_), Some(_)) => Err(ConfigError::Ambiguous { name }),
    }
}

fn parse<T>(get: &impl Fn(&str) -> Option<String>, name: &'static str) -> Result<T, ConfigError>
where
    T: FromStr,
    T::Err: Display,
{
    let value = require(get, name)?;
    value.parse().map_err(|e: T::Err| ConfigError::Invalid {
        name,
        reason: e.to_string(),
        value,
    })
}

#[cfg(test)]
mod tests {
    use std::collections::HashMap;

    use super::*;

    const ALL: [(&str, &str); 4] = [
        ("LOG_LEVEL", "info"),
        ("ORDERS_URL", "http://orders"),
        ("POLL_INTERVAL_SECS", "10"),
        ("OUTBOX_DIR", "/tmp/outbox"),
    ];

    fn config(pairs: &[(&str, &str)]) -> Result<WatchConfig, ConfigError> {
        let map: HashMap<&str, &str> = pairs.iter().copied().collect();
        WatchConfig::read(|name| map.get(name).map(|value| (*value).to_owned()))
    }

    #[test]
    fn complete() -> Result<(), ConfigError> {
        let c = config(&ALL)?;
        assert_eq!(c.poll_interval, Duration::from_secs(10));
        assert_eq!(c.outbox, PathBuf::from("/tmp/outbox"));
        Ok(())
    }

    #[test]
    fn every_variable_is_required() {
        for (name, _) in ALL {
            let rest: Vec<_> = ALL.iter().copied().filter(|(k, _)| *k != name).collect();
            assert_eq!(config(&rest).err(), Some(ConfigError::Missing { name }));
        }
    }

    #[test]
    fn malformed_value_names_the_variable() {
        let pairs = ALL.map(|(k, v)| {
            (
                k,
                if k == "POLL_INTERVAL_SECS" {
                    "often"
                } else {
                    v
                },
            )
        });
        assert!(matches!(
            config(&pairs),
            Err(ConfigError::Invalid {
                name: "POLL_INTERVAL_SECS",
                ..
            })
        ));
    }

    #[test]
    fn a_value_can_come_from_a_file() -> std::io::Result<()> {
        let path = std::env::temp_dir().join(format!("notifier-config-{}", std::process::id()));
        fs::write(&path, "warn\n")?;
        let file = path.to_string_lossy().into_owned();
        let mut pairs = ALL.to_vec();
        pairs[0] = ("LOG_LEVEL_FILE", &file);
        let level = config(&pairs).map(|c| c.log_level);
        fs::remove_file(&path)?;
        assert_eq!(level, Ok("warn".to_owned()));
        Ok(())
    }
}
