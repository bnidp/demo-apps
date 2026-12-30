//! One file per notification, in `/tmp`, which the containers of a pod share. A notification is there until it is
//! sent, also when the sidecar restarts; it is gone with the pod.

use std::{fs, io, path::Path};

use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Notification {
    pub order: u64,
    pub text: String,
}

/// Under another name first: the sidecar must not read half a file.
pub fn put(outbox: &Path, notification: &Notification) -> io::Result<()> {
    let written = outbox.join(format!("{:020}.new", notification.order));
    fs::write(&written, serde_json::to_vec(notification)?)?;
    fs::rename(&written, written.with_extension("json"))
}

/// Hands every notification to `deliver`, the oldest first, and then removes it.
pub fn take_all(outbox: &Path, deliver: impl Fn(&Notification)) -> io::Result<()> {
    let mut files: Vec<_> = fs::read_dir(outbox)?
        .map(|entry| entry.map(|e| e.path()))
        .collect::<Result<_, _>>()?;
    files.retain(|path| path.extension().is_some_and(|e| e == "json"));
    files.sort();
    for path in files {
        deliver(&serde_json::from_slice(&fs::read(&path)?)?);
        fs::remove_file(&path)?;
    }
    Ok(())
}
