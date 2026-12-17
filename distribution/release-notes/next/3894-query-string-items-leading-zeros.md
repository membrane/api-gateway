---
type: fix
area: OpenAPI
---
- OpenAPI validation of query parameters: items of arrays and properties of objects are converted by their schema. A value whose schema allows strings keeps its text, so `?codes=0001` is checked as `"0001"` against `maxLength` or `pattern`, not as the number `1` [#3894](https://github.com/membrane/api-gateway/issues/3894)
- OpenAPI validation of non-exploded object query parameters (`explode: false`): a field that `additionalProperties` does not allow is reported as invalid instead of being ignored
