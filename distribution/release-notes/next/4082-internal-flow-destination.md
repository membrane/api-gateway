---
type: fix
area: HTTP Transport and Runtime
---
- A backend chosen in the flow of an API that is called with `internal://`, e.g. with `destination` or `balancer`, is called. Before, it was ignored: the request went to the `target`, or failed without one. [#4082](https://github.com/membrane/api-gateway/issues/4082)
