---
type: fix
area: HTTP Transport and Runtime
---
- If a plugin fails with a Java `Error` instead of an exception, the client gets a `500` and the flow is aborted, as for an exception. Before, the connection was closed without a response. An internal API with a `schedule` is called again at the next interval after such an error.
