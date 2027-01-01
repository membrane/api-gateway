---
type: fix
area: HTTP Transport and Runtime
---
- HTTP/2: if a backend sends its complete response and closes the connection before the end of the request was sent, that response is returned. Before, the call failed with `HTTP/2 frame sender stopped`, even for a request without a body. An incomplete response still fails. [#4035](https://github.com/membrane/api-gateway/issues/4035)
