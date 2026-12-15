---
type: fix
area: OpenAPI
---
- OpenAPI response validation answers a response body that is not an object, or whose discriminator property is missing or names an unknown type, with `500` instead of `400 Bad Request`, like every other invalid response.
