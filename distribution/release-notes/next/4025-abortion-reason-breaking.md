---
type: breaking
area: Plugins
---
- `abortionReason` is no longer empty when a plugin aborts the flow without an exception, e.g. a script that returns `ABORT`. It then holds a `FlowAbortedException`. An `abort` block that checks for an empty `abortionReason` to detect such an abort has to check for this type instead.
