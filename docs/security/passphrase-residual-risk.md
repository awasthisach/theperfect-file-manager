# Passphrase residual risk (AUD-11)

## Decision
Vault passphrase input uses Compose TextField state, which is a Kotlin String. Strings are immutable and cannot be zeroed on the JVM.

Mitigations in place:
- The UI state is cleared immediately after submit (passphrase = "").
- The value is converted to CharArray at the UI boundary, and only CharArray is passed to the ViewModel and the session layer.

Residual risk: a String copy may remain in the heap until garbage collection, and could be exposed by a memory dump on a compromised device.

Accepted: removing it requires replacing Compose TextField input handling, a separate UI change with its own risk. Revisit when Compose offers a char-buffer based text state.
