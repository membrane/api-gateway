---
type: breaking
area: HTTP Transport and Runtime
---
- An `internal` API with a target `url` without a path no longer calls the backend with `/` for every request, but with the path of the request. If the backend must always get the same path, use a rewriter in the `internal` API. A query in such a `url`, e.g. `http://backend?key=x`, is no longer sent either, set it with the rewriter, too. A target `url` with a path, e.g. `http://backend/orders`, is still used as it is. [#4040](https://github.com/membrane/api-gateway/issues/4040)
