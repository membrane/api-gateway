---
type: breaking
area: HTTP Transport and Runtime
---
- An API with `?` or `#` in its name can no longer be called through an `internal:` target, because the name now ends there. If the part before it is the id or name of another API, that API is called instead. Rename the API. [#4011](https://github.com/membrane/api-gateway/issues/4011)
