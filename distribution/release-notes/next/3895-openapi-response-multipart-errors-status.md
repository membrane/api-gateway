---
type: fix
area: OpenAPI
---
- OpenAPI response validation answers an invalid `multipart/form-data` response body (for example a missing required part, or a part with the wrong `Content-Type`) with `500` instead of `400 Bad Request`, like every other invalid response. A body or part that cannot be parsed, e.g. a part that is not valid JSON, is answered with `502 Bad Gateway`.
