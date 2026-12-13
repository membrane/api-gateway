---
type: fix
area: HTTP Transport and Runtime
---
- A backend connection is closed when its response cannot be read, e.g. because the response is rejected with `502` or the read times out. Before, the next request on the same client connection could be sent on it and get the rest of the failed response, and a retry or a `CONNECT` through a proxy left it open.
