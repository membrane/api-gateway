---
type: fix
area: OpenAPI
---
- OpenAPI security validation: the scopes of a security requirement are only taken from a scheme of the same type. An OpenAPI with an `oauth2` and an `apiKey` scheme no longer accepts a scope that the caller only has through the API key for an `oauth2` requirement, and the other way round. Scopes for `oauth2` and `openIdConnect` still come from `oauth2` or `jwtAuth`.
