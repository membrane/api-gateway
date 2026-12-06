---
type: fix
area: HTTP Transport and Runtime
---
- When a backend answers a request with `Expect: 100-continue` with a final status instead of `100 Continue`, e.g. with a `401`, the request body is not sent, and the connection to the backend is now closed after the response. Before, it was reused for the next request, although the backend may still read the announced body from it (RFC 9110, section 10.1.1).
