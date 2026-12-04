use super::{Error, Result, Session, Shared, Socket, Value, field, json, send, validate_uuid};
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
    let mut frame =
        json!({"v":3,"t":"input.clear.result","session_id":session.id(),"ref":reference});
    let result = match kind {
        "input.clear.prepare" => match shared.receiver.prepare_clear(session.clone()).await {
            Ok((ticket, application)) => {
                frame["status"] = json!("ready");
                frame["ticket"] = json!(ticket);
                frame["ttl_ms"] = json!(15000);
                frame["application"] = json!(application);
                Ok(None)
            }
            Err(error) => Err(error),
        },
        "input.clear" => shared
            .receiver
            .commit_clear(
                session.clone(),
                reference.into(),
                field(value, "ticket")?.into(),
                connection.0.clone(),
            )
            .await
            .map(Some),
        "input.clear.query" => {
            shared
                .receiver
                .query_clear(session.clone(), reference.into())
                .await
        }
        _ => return Err(Error::Protocol("UNKNOWN_OPERATION")),
    };
    match result {
        Ok(Some(receipt)) => {
            frame["status"] = json!(match receipt.st.key() {
                "injected" => "cleared",
                "executing" => "executing",
                "failed" => "rejected",
                "uncertain" | "uncertain_acknowledged" => "uncertain",
                _ => return Err(Error::Protocol("STATE_CONFLICT")),
            });
            if let Some(reason) = receipt.reason {
                frame["reason"] = json!(reason);
            }
        }
        Ok(None) if kind != "input.clear.prepare" => frame["status"] = json!("not_found"),
        Ok(None) => {}
        Err(voicelink_receiver::Error::Protocol(reason)) => {
            frame["status"] = json!(if reason == "CLEAR_ALREADY_EMPTY" {
                "already_empty"
            } else {
                "rejected"
            });
            frame["reason"] = json!(reason);
        }
        Err(error) => return Err(error.into()),
    }
    send(socket, &frame).await
}
