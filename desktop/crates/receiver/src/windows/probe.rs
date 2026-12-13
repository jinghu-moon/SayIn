//! One bounded read-only queue per native receiver. No provider calls on
//! the ledger, transport executor or serial input thread during preflight.
use super::uia::Automation;
use async_io::Timer;
use futures_channel::oneshot;
use futures_lite::future;
use std::{
    panic::{AssertUnwindSafe, catch_unwind},
    sync::mpsc,
    thread,
    time::{Duration, Instant},
};

pub(crate) const PREVIEW_BUDGET: Duration = Duration::from_millis(150);
// Timer wakeups on the tested Windows host arrived up to 15 ms late.
// Reserve one tick plus dispatch time within the caller's budget.
const WAKE_MARGIN: Duration = Duration::from_millis(20);
type Job = Box<dyn FnOnce(&Automation) + Send>;

pub(crate) struct Probe(mpsc::SyncSender<Job>);

impl Probe {
    pub(crate) fn start() -> std::io::Result<Self> {
        let (sender, jobs) = mpsc::sync_channel::<Job>(1);
        thread::Builder::new()
            .name("sayin-uia".into())
            .spawn(move || {
                let mut client = Automation::new().ok();
                for job in jobs {
                    if client.is_none() {
                        client = Automation::new().ok();
                    }
                    if let Some(active) = &client
                        && catch_unwind(AssertUnwindSafe(|| job(active))).is_err()
                    {
                        client = None;
                    }
                }
            })?;
        Ok(Self(sender))
    }

    /// Each call owns its reply channel. Cancellation or expiry drops the
    /// receiver, so a late result cannot become another request's reply.
    pub(crate) async fn run<T: Send + 'static>(
        &self,
        deadline: Instant,
        inspect: impl FnOnce(&Automation) -> T + Send + 'static,
    ) -> Option<T> {
        let wake = deadline.checked_sub(WAKE_MARGIN)?;
        if Instant::now() >= wake {
            return None;
        }
        let (reply, result) = oneshot::channel();
        self.0
            .try_send(Box::new(move |client| {
                if reply.is_canceled() || Instant::now() >= deadline {
                    return;
                }
                let output = inspect(client);
                if Instant::now() < deadline {
                    let _ = reply.send(output);
                }
            }))
            .ok()?;
        future::or(
            async {
                Timer::at(wake).await;
                None
            },
            async { result.await.ok() },
        )
        .await
        .filter(|_| Instant::now() < deadline)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use futures_lite::future::{block_on, poll_once};

    #[test]
    fn timeout_discards_late_results_and_bounds_pending_work() {
        let probe = Probe::start().unwrap();
        let (release, blocked) = mpsc::channel();
        let (started, active) = mpsc::channel();
        let start = Instant::now();
        let result = block_on(probe.run(start + PREVIEW_BUDGET, move |_| {
            started.send(thread::current().id()).unwrap();
            blocked.recv_timeout(Duration::from_secs(3)).unwrap();
            7
        }));
        let elapsed = start.elapsed();
        let owner = active.try_recv().expect("first probe actually started");
        assert_eq!(result, None);
        assert!(
            (PREVIEW_BUDGET - WAKE_MARGIN..=PREVIEW_BUDGET).contains(&elapsed),
            "{elapsed:?}"
        );
        println!("caller returned after {elapsed:?}, provider still blocked");

        // One pending item at most. A cancelled one cannot run later.
        let (called, observed) = mpsc::channel();
        let mut pending = Box::pin(
            probe.run(Instant::now() + Duration::from_secs(3), move |_| {
                called.send(()).unwrap();
            }),
        );
        assert!(block_on(poll_once(&mut pending)).is_none());
        for i in 0..100 {
            assert_eq!(
                block_on(probe.run(Instant::now() + PREVIEW_BUDGET, move |_| i)),
                None
            );
        }
        drop(pending);
        release.send(()).unwrap();
        assert!(matches!(
            observed.recv_timeout(Duration::from_secs(2)),
            Err(mpsc::RecvTimeoutError::Disconnected)
        ));
        let next = block_on(probe.run(Instant::now() + PREVIEW_BUDGET, |_| {
            (thread::current().id(), 9)
        }));
        assert_eq!(next, Some((owner, 9)));
    }

    #[test]
    fn panic_and_expired_request_do_not_poison_next_probe() {
        let probe = Probe::start().unwrap();
        let expired = block_on(probe.run(Instant::now(), |_| panic!("expired task ran")));
        assert_eq!(expired, None::<()>);
        let (started, observed) = mpsc::channel();
        let failed = block_on(
            probe.run(Instant::now() + Duration::from_secs(2), move |_| {
                started.send(()).unwrap();
                panic!("test provider")
            }),
        );
        observed.try_recv().expect("fault was injected");
        assert_eq!(failed, None::<()>);
        assert_eq!(
            block_on(probe.run(Instant::now() + Duration::from_secs(2), |_| 42)),
            Some(42)
        );
    }
}
