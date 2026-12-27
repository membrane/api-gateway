---
type: fix
area: HTTP Transport and Runtime
---
- With `retryInit: true`, a call to an `internal://` target whose API could not be initialized fails with `500`. The log says that the API is not active; outside production mode, the response does too. Before, the flow of that API ran although some of its plugins might not have been initialized. [#4015](https://github.com/membrane/api-gateway/issues/4015)
- If a call to an `internal://` target fails because the API is unknown or not active, the abort handlers of all APIs called before are run. Before, some were skipped, so for example a `throttle` slot was not released. [#4015](https://github.com/membrane/api-gateway/issues/4015)
