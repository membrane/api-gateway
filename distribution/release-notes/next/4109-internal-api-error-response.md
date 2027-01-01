---
type: fix
area: HTTP Transport and Runtime
---
- If a plugin of an API that is called with `internal://` fails with an exception while the request is processed, the error response describes the failure, as for an API that is called directly. For example, a request body that cannot be decoded is answered with `400`. Before, the client got a generic `500` that did not name the cause. [#4109](https://github.com/membrane/api-gateway/issues/4109)
