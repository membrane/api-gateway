---
type: fix
area: HTTP Transport and Runtime
---
- HTTP/2: Membrane respects the SETTINGS_MAX_HEADER_LIST_SIZE a client or backend announces. A response whose header fields exceed the client's limit is replaced by a 502, which the client can read, instead of being dropped or making the client close the connection. A request whose header fields exceed the backend's limit is not sent; the call fails like a refused connection and is retried on another node if there is one. A trailer over the limit resets the stream, so the message does not look complete without it.
