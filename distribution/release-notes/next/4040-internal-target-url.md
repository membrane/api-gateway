---
type: fix
area: HTTP Transport and Runtime
---
- An `internal` API with a target `url` without a path, e.g. `http://backend`, passes the path of the request on to the backend, like every other API. Before, the backend was always called with `/`. [#4040](https://github.com/membrane/api-gateway/issues/4040)
