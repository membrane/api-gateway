---
type: fix
area: HTTP Transport and Runtime
---
- A request or response with a NUL character in a header value is rejected, as RFC 9110, section 5.5 allows: a request with `400`, a backend response with `502`. HTTP/2 already did this.
