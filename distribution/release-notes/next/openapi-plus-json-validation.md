---
type: breaking
area: OpenAPI
---
- OpenAPI validation: a request or response body declared with a `+json` media type, e.g. `application/merge-patch+json`, `application/problem+json` or `application/vnd.api+json`, is validated against its schema like `application/json`. Before, such bodies were not validated, so requests that passed may now be answered with `400`.
