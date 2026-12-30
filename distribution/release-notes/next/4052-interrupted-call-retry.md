---
type: fix
area: HTTP Transport and Runtime
---
- HTTP client: a call that is interrupted, e.g. when the gateway shuts down, is no longer retried after a 408 or, with `failOverOn5XX`, a retryable 5xx. The response already received is returned. Before, the request was sent to the next node, or with a single node the response was lost [#4052](https://github.com/membrane/api-gateway/issues/4052)
