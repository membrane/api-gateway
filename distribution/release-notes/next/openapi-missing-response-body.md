---
type: breaking
area: OpenAPI
---
- OpenAPI validation: a response without a body, where the API specification describes content for its status code, is answered with `500` "Response has no body, but the API specification describes one.". Before, an empty JSON response was answered with `500` caused by an internal error, and an empty response of a type that is not validated, such as `text/plain`, passed. Responses to `HEAD` and `1xx`, `204`, `205` and `304` responses carry no content and are accepted without a body, even when the specification describes content for them.
