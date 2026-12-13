---
type: feature
area: Security
---
- `oauth2Client` has a new option, `clientAuthentication`. With `client_secret_post` it sends the client id and secret in the request body. With `client_secret_basic_unencoded` it sends them without URL-encoding in the Basic header, for authorization servers such as SAP that do not URL-decode them. The default, `client_secret_basic`, does not change. [#3905](https://github.com/membrane/api-gateway/pull/3905)
