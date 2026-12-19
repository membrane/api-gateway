---
type: breaking
area: OpenAPI
---
- OpenAPI validation of object query parameters: a field that `additionalProperties` does not allow is reported, instead of being ignored. For `explode: false` this applies to every field of the parameter. For `explode: true`, where each field is a query parameter of its own, a query parameter that no declared parameter and no object accepts is reported: with the error of the `additionalProperties` schema if exactly one exploded object has such a schema, otherwise as unknown. A declared query parameter is no longer collected as an additional property of an exploded object as well. Requests that passed with such query parameters are now rejected with `400`. [#3894](https://github.com/membrane/api-gateway/issues/3894)
