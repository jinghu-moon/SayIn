//! Verifies the receiver and an isolated PowerShell bridge against synthetic input.
use sayin_receiver::{
    Error as ReceiverError,
    protocol::{State, TargetAction::Clear},
    windows_input::{NativeInput, open_ledger},
    worker::Receiver,
};
use std::{
    error::Error,
    fs,
    path::Path,
    sync::{Arc, atomic::AtomicBool},
    time::Duration,
};
use uuid::Uuid;
use zeroize::Zeroizing;

type Result<T> = std::result::Result<T, Box<dyn Error>>;

async fn observe(directory: &Path, line: &str) -> Result<()> {
    for _ in 0..100 {
        if fs::read_to_string(directory.join("events.txt"))?.contains(line) {
            return Ok(());
        }
        tokio::time::sleep(Duration::from_millis(50)).await;
    }
    Err(format!("Fixture did not report {line}").into())
}

#[tokio::main]
async fn main() -> Result<()> {
    let directory = std::env::var_os("LOCALAPPDATA").ok_or("Missing fixture directory")?;
    let directory = Path::new(&directory);
    observe(directory, "case=fill;len=28;").await?;
    let ledger = directory.join(Uuid::new_v4().to_string());
    fs::create_dir(&ledger)?;
    let receiver = Receiver::start(open_ledger(&ledger)?, NativeInput::default())?;
    let device = Uuid::new_v4().to_string();
    let token = || Zeroizing::new(vec![9; 32]);
    receiver
        .provision_device(device.clone(), token(), "Fixture".into())
        .await?;
    let session = receiver.authenticate(device.clone(), token()).await?;
    let control = receiver.bind_target(Uuid::new_v4().to_string()).await?;
    receiver.resume(control.state_rev, false).await?;

    let rejected = Uuid::new_v4().to_string();
    let (first, _) = receiver
        .prepare_target_action(Clear, session.clone(), rejected.clone())
        .await?;
    fs::write(directory.join("case.txt"), "edit")?;
    observe(directory, "case=edit;len=36;").await?;
    let alive = Arc::new(AtomicBool::new(false));
    receiver
        .commit_target_action(
            Clear,
            session.clone(),
            rejected.clone(),
            first,
            alive.clone(),
        )
        .await?;
    tokio::time::sleep(Duration::from_secs(2)).await;
    let result = receiver
        .query_target_action(Clear, session.clone(), rejected)
        .await?
        .ok_or("Missing rejection")?;
    assert_eq!(result.st, State::Failed);
    assert_eq!(result.reason.as_deref(), Some("clear_target_changed"));
    fs::write(directory.join("case.txt"), "check_changed")?;
    observe(directory, "case=check_changed;len=36;").await?;
    println!("An edit after confirmation leaves the original shell input intact");

    let accepted = Uuid::new_v4().to_string();
    let (ticket, _) = receiver
        .prepare_target_action(Clear, session.clone(), accepted.clone())
        .await?;
    receiver
        .commit_target_action(
            Clear,
            session.clone(),
            accepted.clone(),
            ticket.clone(),
            alive.clone(),
        )
        .await?;
    tokio::time::sleep(Duration::from_secs(2)).await;
    let result = receiver
        .commit_target_action(
            Clear,
            session.clone(),
            accepted.clone(),
            ticket.clone(),
            alive.clone(),
        )
        .await?;
    assert_eq!(result.st, State::Injected);
    assert!(
        receiver
            .commit_target_action(
                Clear,
                session.clone(),
                Uuid::new_v4().to_string(),
                ticket,
                alive.clone()
            )
            .await
            .is_err()
    );
    fs::write(directory.join("case.txt"), "check_empty")?;
    observe(directory, "case=check_empty;len=0;").await?;
    assert!(matches!(
        receiver
            .prepare_target_action(Clear, session.clone(), Uuid::new_v4().to_string())
            .await,
        Err(ReceiverError::Protocol("CLEAR_ALREADY_EMPTY"))
    ));
    fs::write(directory.join("case.txt"), "undo")?;
    observe(directory, "case=undo;len=36;").await?;
    let session = receiver.authenticate(device, token()).await?;
    let result = receiver
        .query_target_action(Clear, session.clone(), accepted.clone())
        .await?
        .ok_or("Missing durable result")?;
    assert_eq!(result.st, State::Injected);
    assert!(
        receiver
            .commit_target_action(
                Clear,
                session.clone(),
                accepted,
                Uuid::new_v4().to_string(),
                alive
            )
            .await
            .is_err()
    );
    assert!(
        receiver
            .history(Default::default())
            .await?
            .entries
            .is_empty()
    );
    receiver.shutdown().await?;
    fs::remove_dir_all(ledger)?;
    println!("Clear, empty check, PSReadLine undo, exact deduplication and reconnect query passed");
    Ok(())
}
