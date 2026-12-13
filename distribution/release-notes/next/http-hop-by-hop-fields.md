---
type: breaking
area: HTTP Transport and Runtime
---
- The hop-by-hop fields `Keep-Alive`, `Proxy-Connection`, `TE` and `Trailer` of a client request, and `Upgrade` unless the client requests an upgrade, are removed when the request arrives. The same fields of a backend response are removed when the response arrives. The trailer of a chunked request or response loses these fields and `Connection` as well. Plugins and scripts no longer see them, and they are not forwarded. Fields a plugin sets in the flow, e.g. `Keep-Alive` on a response, are still sent.
- `Connection` is replaced with Membrane's own options when a message is sent on, so a `Connection` field set in the flow is not sent. A `close` set in the flow no longer closes the connection to the backend, which can now be reused: whether it is reused is decided when the response arrives. A `close` set on a response still closes the connection to the client, and is sent as Membrane's own option.
