---
type: fix
area: HTTP Transport and Runtime
---
- With `retryInit: true`, a call to an `internal://` target whose API could not be initialized fails with `500` and a message that the API is not active. Before, the flow of that API ran although some of its plugins might not have been initialized. [#4015](https://github.com/membrane/api-gateway/issues/4015)
