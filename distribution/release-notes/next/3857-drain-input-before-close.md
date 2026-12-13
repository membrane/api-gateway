---
type: fix
area: HTTP Transport and Runtime
---
- When Membrane closes a client connection before it has read the whole request, e.g. after rejecting a large upload without reading its body, or after answering `400`, `414`, `431`, `501` or `505` to a request it cannot parse, it now reads and discards what the client still sends, for up to 2 seconds or 1 MB, before closing. Before, the connection was closed right away, so the operating system reset it, and the client could lose the response and report a connection reset instead. [#3857](https://github.com/membrane/api-gateway/issues/3857)
