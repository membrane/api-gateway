---
type: improvement
area: Plugins
---
- `abortionReason` is now also set when an expression in `setProperty`, `setHeader`, `setBody`, `if`, `choose` or `for`, a `template`, a `call` or a `jmsProducer` fails, and for exceptions inside `request`, `response` and `abort` blocks. An `abort` block can log the cause with `${property.abortionReason}`. The text can contain data from the request.
- If a plugin aborts the flow without an exception, e.g. a script that returns `ABORT`, `abortionReason` names the plugin: `groovy aborted the REQUEST flow.`
- An exception in a plugin of an `internal` API that is called with `internal://` is now available as `abortionReason`.
- `abortionReason` keeps the first cause if a plugin inside an `if`, `choose`, `for` or `chain` in an `abort` block fails as well.
