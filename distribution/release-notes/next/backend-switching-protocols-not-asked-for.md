---
type: fix
area: HTTP Transport and Runtime
---
- A backend `101 Switching Protocols` to a protocol the request did not ask for, or that the API does not allow, is answered with `502 Bad Gateway`, and the backend connection is closed (RFC 9110 §7.8). Before, the `101` was passed on and the backend connection could be reused.
- A `CONNECT` sent through an upstream proxy sets up a tunnel only when the proxy answers with a `2xx` status. Any other answer, a `1xx` such as `101` included, results in `502 Bad Gateway`. Before, the tunnel was set up for any status below `300`.
