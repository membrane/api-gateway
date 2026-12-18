---
type: fix
area: HTTP Transport and Runtime
---
- A backend `101 Switching Protocols` to a protocol the request did not ask for, or that the API does not allow, is answered with `502 Bad Gateway`, and the backend connection is closed (RFC 9110 §7.8). Before, the `101` was passed on and the backend connection could be reused.
