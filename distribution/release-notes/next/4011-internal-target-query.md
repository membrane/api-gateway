---
type: fix
area: HTTP Transport and Runtime
---
- An API is found if the target of an `internal` API names it with a query string directly after the name, e.g. `internal://orders?x=1`. Before, the query was taken as part of the name and the call failed with `500`. [#4011](https://github.com/membrane/api-gateway/issues/4011)
