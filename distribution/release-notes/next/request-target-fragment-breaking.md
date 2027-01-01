---
type: breaking
area: HTTP Transport and Runtime
---
- A request target with a fragment, such as `/orders/5#x`, is rejected with `400 Bad Request` (problem type `invalid-path`), also in an absolute-form target. RFC 9112 (section 3.2) does not allow a fragment in a request target. Before, the request was forwarded without the fragment. A percent-encoded `%23` in the path or the query is still accepted, and a forward proxy (`proxy`) passes absolute URIs on unchanged.
