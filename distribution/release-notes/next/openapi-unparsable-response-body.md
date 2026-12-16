---
type: fix
area: OpenAPI
---
- A backend response whose JSON body is validated against a schema and does not parse is answered with `502 Bad Gateway` instead of `400`, and the error no longer calls it the request body. Parse errors of JSON and XML bodies read "Body cannot be parsed as JSON" or "Body cannot be parsed as XML".
