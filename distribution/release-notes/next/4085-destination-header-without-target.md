---
type: fix
area: HTTP Transport and Runtime
---
- An `api` without a `target`, with an `internal://` target or with a template in the host of the target `url`, now runs its flow if the request has a `Destination` header (WebDAV `COPY` and `MOVE`) that names the gateway. Before, it answered with `500`. The header is left unchanged in that case. [#4085](https://github.com/membrane/api-gateway/issues/4085)
