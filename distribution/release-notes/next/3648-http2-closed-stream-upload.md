---
type: fix
area: HTTP Transport and Runtime
---
- HTTP/2: when a stream is closed while its body is still being sent, e.g. because the backend resets it during a large upload, the call now fails at once. If the backend had already sent its complete response, e.g. a 413, and then ended the upload with RST_STREAM NO_ERROR, that response is returned. Before, the thread sending the body waited for flow-control window that never came, until the connection was closed.
