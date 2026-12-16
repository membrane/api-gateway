---
type: fix
area: OpenAPI
---
- OpenAPI validation answers a response body that is validated against a schema and is not valid JSON, or exceeds the JSON limits, with 502 and reports it as the response. Before, it answered 400 with "Request body cannot be parsed as JSON". A request body that exceeds the limits gets 400 with a message that names the limits.
