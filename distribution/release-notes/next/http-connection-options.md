---
type: fix
area: HTTP Transport and Runtime
---
- Membrane handles `Connection` as RFC 9110, section 7.6.1 asks of an intermediary: the fields a `Connection` header names are removed when a request or response arrives, and from the trailer of a chunked body when it is read, and each connection gets Membrane's own `Connection` options: `Upgrade` for an allowed protocol upgrade, `close` when Membrane closes the connection, otherwise none. Before, the client's `Connection` was sent to the backend and the backend's to the client, together with the fields they named.
- `close` is recognized among several options and in any `Connection` line, e.g. `Connection: keep-alive, close`. Before, the connection was closed after the response only if the first `Connection` field was exactly `close`. The same applies to `Proxy-Connection`.
- A client's `Connection: close` no longer closes the connection to the backend, which can now be reused.
