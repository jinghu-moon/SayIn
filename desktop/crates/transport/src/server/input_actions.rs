//! Inspection is transient. Only execution IDs participate in receipt tracking.
use super::{
    DispatchState, Error, Receipt, Result, Session, Shared, Socket, Value, field, json, send,
    send_receipt, validate_uuid,
};
use sayin_receiver::{
    input_action::FocusedInputSnapshot,
    protocol::{InputAction, State},
};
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
    state: &mut DispatchState<'_>,
) -> Result<()> {
    // v, t and session_id were checked by the enclosing control dispatcher.
    let fields = value
        .as_object()
        .ok_or(Error::Protocol("BAD_MESSAGE"))?
        .len();
    if kind == "input.inspect" {
        if fields != 6 {
            return Err(Error::Protocol("BAD_MESSAGE"));
        }
        let reference = field(value, "ref")?;
        validate_uuid(reference)?;
        let action = match field(value, "action")? {
            "clear" => InputAction::Clear,
            "submit" => InputAction::Submit,
            _ => return Err(Error::Protocol("BAD_MESSAGE")),
        };
        let preview = value["preview"]
            .as_bool()
            .ok_or(Error::Protocol("BAD_MESSAGE"))?;
        let mut frame = json!({"v":3,"t":"input.inspected","session_id":session.id(),"ref":reference,"action":action});
        let mut snapshot = preview.then_some(FocusedInputSnapshot::Unavailable);
        let plan = shared
            .receiver
            .inspect_input(action, session.clone(), preview)
            .await
            .and_then(|inspection| {
                snapshot = inspection.snapshot;
                inspection.action
            });
        match plan {
            Ok(plan) => {
                frame["id"] = json!(plan.id);
                frame["surface"] = json!(plan.surface);
                frame["method"] = json!(plan.method);
                frame["application"] = json!(plan.application);
                frame["availability"] = json!(plan.availability);
            }
            Err(sayin_receiver::Error::Protocol(reason)) => {
                frame["availability"] = json!("blocked");
                frame["reason"] = json!(reason);
            }
            Err(error) => return Err(error.into()),
        }
        if let Some(card) = snapshot {
            frame["snapshot"] = serde_json::to_value(&card)?;
        }
        let result = send(socket, &frame).await;
        if let Some(Value::String(text)) = frame
            .get_mut("snapshot")
            .and_then(|card| card.get_mut("text"))
        {
            zeroize::Zeroize::zeroize(text);
        }
        return result;
    }
    if fields != 4 {
        return Err(Error::Protocol("BAD_MESSAGE"));
    }
    let id = field(value, "id")?;
    validate_uuid(id)?;
    if state.tracked.len() >= 16 && !state.tracked.contains_key(id) {
        return Err(Error::Protocol("TRACKING_LIMIT"));
    }
    let result = shared
        .receiver
        .execute_input(session.clone(), id.into(), state.input_connection.0.clone())
        .await;
    match result {
        Ok(receipt) => {
            send_receipt(socket, session, &receipt).await?;
            if receipt.st.is_terminal() {
                state.tracked.remove(id);
            } else {
                state.tracked.insert(id.into(), receipt);
            }
            Ok(())
        }
        Err(sayin_receiver::Error::Protocol(reason)) => {
            send(
                socket,
                &json!({
                    "v":3,"t":"input.result","session_id":session.id(),"id":id,
                    "status":"rejected","reason":reason
                }),
            )
            .await
        }
        Err(error) => Err(error.into()),
    }
}

pub(super) async fn send_result(
    socket: &mut Socket,
    session: &Session,
    receipt: &Receipt,
    action: InputAction,
) -> Result<()> {
    let status = match receipt.st {
        State::Executing => "executing",
        State::Injected if action == InputAction::Clear && receipt.confirmed == Some(true) => {
            "cleared"
        }
        State::Injected => "requested",
        State::Failed => "rejected",
        State::Uncertain | State::UncertainAcknowledged => "uncertain",
        _ => return Err(Error::Protocol("STATE_CONFLICT")),
    };
    let mut frame = json!({"v":3,"t":"input.result","session_id":session.id(),"id":receipt.id,
        "action":action,"method":receipt.method,"status":status,"request_rev":receipt.request_rev});
    if let Some(reason) = &receipt.reason {
        frame["reason"] = json!(reason);
    }
    if receipt.st == State::Uncertain && receipt.uncertain_scope.is_some() {
        frame["review_required"] = json!(true);
    }
    send(socket, &frame).await
}
