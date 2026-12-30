//! Tells customers that their order is on its way. A worker without HTTP, in two containers of one image:
//!
//! - [`watch`]: asks the orders of the shop for new ones and writes a notification for each
//! - [`send`]: the sidecar that sends what was written
//! - [`outbox`]: the directory between them
//! - [`traces`]: spans of the calls
//! - [`config`]: settings from the environment, all required

pub mod config;
pub mod outbox;
pub mod send;
pub mod traces;
pub mod watch;
