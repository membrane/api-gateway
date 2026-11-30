---
type: fix
area: HTTP Transport and Runtime
---
- HTTP/2: when a stream is closed while its body is still being sent, e.g. because the backend resets it during a large upload, the call now fails at once. Before, the thread sending the body waited for flow-control window that never came, until the connection was closed.
