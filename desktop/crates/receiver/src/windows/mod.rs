//! Windows input-action probing and native input primitives.
pub(crate) mod actions;
mod edit;
pub(crate) mod focus;
pub(crate) mod keyboard;
pub(crate) mod probe;
pub(crate) mod snapshot;
mod terminal;
pub(crate) mod uia;

#[cfg(test)]
mod tests;
