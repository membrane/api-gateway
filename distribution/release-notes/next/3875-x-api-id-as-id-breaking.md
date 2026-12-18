---
type: breaking
area: OpenAPI
---
- `x-api-id` in the `info` of an OpenAPI document no longer sets the name of the `api`. The name is taken from the title, like for documents without `x-api-id`. This changes, e.g., the `rule` label of the Prometheus metrics and log messages. Set `name` to keep the old name [#3875](https://github.com/membrane/api-gateway/issues/3875)
- The `x-api-id` is now the id of the `api` (see above), so it has to be unique: two `api`s that deploy the same OpenAPI document, e.g. on an internal and an external port, stop the gateway at startup. Give each of them an `id`. Also, as ids win over names, `internal://<x>` and `/api/<x>` in the admin API reach the `api` whose `x-api-id` is `<x>`, not another proxy named `<x>` [#3875](https://github.com/membrane/api-gateway/issues/3875)
