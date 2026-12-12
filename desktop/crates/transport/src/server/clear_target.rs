use super::{Error, Result, Session, Shared, Socket, Value, field, json, send, validate_uuid};
use sayin_receiver::protocol::TargetAction;
use std::sync::{
    Arc,
    atomic::{AtomicBool, Ordering},
};

#[derive(Default)]
pub(super) struct Connection(Arc<AtomicBool>);

impl Drop for Connection {
    fn drop(&mut self) {
        self.0.store(true, Ordering::Release);
    }
}

pub(super) async fn dispatch(
    shared: &Shared,
    socket: &mut Socket,
    session: &Session,
    value: &Value,
    kind: &str,
    connection: &Connection,
) -> Result<()> {
    let reference = field(value, "ref")?;
    validate_uuid(reference)?;
    let action = if kind.starts_with("input.clear") {
        TargetAction::Clear
    } else {
        TargetAction::Submit
    };
    let response_type = match action {
        TargetAction::Clear => "input.clear.result",
        TargetAction::Submit => "input.submit.result",
    };
    let mut frame = json!({"v":3,"t":response_type,"session_id":session.id(),"ref":reference});
    let preparing = kind.ends_with(".prepare");
    let result = match kind {
        "input.clear.prepare" | "input.submit.prepare" => match shared
            .receiver
            .prepare_target_action(action, session.clone(), reference.into())
            .await
        {
            Ok((ticket, application)) => {
                frame["status"] = json!("ready");
                frame["ticket"] = json!(ticket);
                frame["ttl_ms"] = json!(15000);
                frame["application"] = json!(application);
                Ok(None)
            }
            Err(error) => Err(error),
        },
        "input.clear" | "input.submit" => shared
            .receiver
            .commit_target_action(
                action,
                session.clone(),
                reference.into(),
                field(value, "ticket")?.into(),
                connection.0.clone(),
            )
            .await
            .map(Some),
        "input.clear.query" | "input.submit.query" => {
            shared
                .receiver
                .query_target_action(action, session.clone(), reference.into())
                .await
        }
        _ => return Err(Error::Protocol("UNKNOWN_OPERATION")),
    };
    match result {
        Ok(Some(receipt)) => {
            frame["status"] = json!(match receipt.st.key() {
                "injected" => match action {
                    TargetAction::Clear
                        if receipt.method.as_deref()
                            == Some(sayin_receiver::protocol::CLEAR_UNVERIFIED_METHOD) =>
                    {
                        "clear_requested_unverified"
                    }
                    TargetAction::Clear => "cleared",
                    TargetAction::Submit => "submit_requested_unverified",
                },
                "executing" => "executing",
                "failed" => "rejected",
                "uncertain" | "uncertain_acknowledged" => "uncertain",
                _ => return Err(Error::Protocol("STATE_CONFLICT")),
            });
            if let Some(reason) = receipt.reason {
                frame["reason"] = json!(reason);
            }
        }
        Ok(None) if !preparing => frame["status"] = json!("not_found"),
        Ok(None) => {}
        Err(sayin_receiver::Error::Protocol(reason)) => {
            frame["status"] = json!(
                if matches!(reason, "CLEAR_ALREADY_EMPTY" | "SUBMIT_EMPTY") {
                    "already_empty"
                } else {
                    "rejected"
                }
            );
            frame["reason"] = json!(reason);
        }
        Err(error) => return Err(error.into()),
    }
    send(socket, &frame).await
}
