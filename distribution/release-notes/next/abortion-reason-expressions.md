---
type: improvement
area: Plugins
---
- `abortionReason` is now also set when an expression in `setProperty`, `setHeader`, `setBody`, `if`, `choose` or `for`, a `template`, a `call` or a `jmsProducer` fails, and for exceptions inside `request`, `response` and `abort` blocks. An `abort` block can log the cause with `${property.abortionReason}`.
