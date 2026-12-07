---
type: fix
area: OpenAPI
---
- OpenAPI validation now validates every line of a header that is sent more than once (RFC 9110 §5.3). Before, only the last line was validated, so `X-Token: foo` followed by `X-Token: 1` passed an `integer` schema. The lines are now combined into one value separated by `, ` before validation. This applies to request headers (400) and response headers (500). [#3893](https://github.com/membrane/api-gateway/issues/3893)
