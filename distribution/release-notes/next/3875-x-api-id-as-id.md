---
type: improvement
area: OpenAPI
---
- An `api` with one OpenAPI document and no configured `id` takes its id from `x-api-id` in the document's `info`. It can then be referenced, e.g. as `internal://<x-api-id>` or `/api/<x-api-id>` in the admin API. A configured `id` wins. An `x-api-id` that is not a valid id, e.g. `Order API`, or not a string, e.g. an unquoted `1.10`, is ignored with a warning. An `api` with several OpenAPI documents takes no id from them [#3875](https://github.com/membrane/api-gateway/issues/3875)
