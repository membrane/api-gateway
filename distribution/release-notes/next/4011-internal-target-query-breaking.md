---
type: breaking
area: HTTP Transport and Runtime
---
- An API with `?` or `#` in its name can no longer be called through an `internal:` target, because the name now ends there. Rename the API. [#4011](https://github.com/membrane/api-gateway/issues/4011)
