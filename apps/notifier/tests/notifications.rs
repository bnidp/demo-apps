//! From the orders of the shop to what the sidecar sends.

use std::{cell::RefCell, fs, io};

use service::{
    outbox::{self, Notification},
    watch::{Order, announce, newest_of},
};

fn orders(ids: &[u64]) -> Vec<Order> {
    ids.iter()
        .map(|&id| Order {
            id,
            tracking_code: format!("T-{id}"),
        })
        .collect()
}

fn ids(notifications: &[Notification]) -> Vec<u64> {
    notifications.iter().map(|n| n.order).collect()
}

#[test]
fn only_orders_made_after_the_start_are_announced() {
    let first = orders(&[2, 1]);
    assert!(announce(&first, None).is_empty());
    let newest = newest_of(&first, None);
    assert_eq!(newest, Some(2));
    assert_eq!(ids(&announce(&orders(&[4, 3, 2, 1]), newest)), [3, 4]);
    assert_eq!(newest_of(&[], Some(4)), Some(4));
    assert_eq!(ids(&announce(&orders(&[1]), newest_of(&[], None))), [1]);
}

#[test]
fn the_outbox_gives_everything_once_and_in_order() -> io::Result<()> {
    let outbox = std::env::temp_dir().join(format!("notifier-outbox-{}", std::process::id()));
    fs::create_dir_all(&outbox)?;
    for notification in announce(&orders(&[10, 9]), Some(0)) {
        outbox::put(&outbox, &notification)?;
    }
    // Half written: not for the sidecar yet.
    fs::write(outbox.join("11.new"), "{")?;
    let sent = RefCell::new(Vec::new());
    outbox::take_all(&outbox, |n| sent.borrow_mut().push(n.clone()))?;
    outbox::take_all(&outbox, |n| sent.borrow_mut().push(n.clone()))?;
    fs::remove_dir_all(&outbox)?;
    assert_eq!(ids(&sent.borrow()), [9, 10]);
    assert_eq!(sent.borrow()[0].text, "Order 9 is on its way: T-9");
    Ok(())
}
