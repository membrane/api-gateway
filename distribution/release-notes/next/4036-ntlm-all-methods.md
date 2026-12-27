---
type: fix
area: Plugins
---
- `ntlm`: after the login, a request is repeated with its method, header fields and body. Before, every request except `HEAD` was sent as a `GET` without the body and the other header fields, so a `POST`, `PUT`, `PATCH` or `DELETE` was never executed, although the client could get a `200`. [#4036](https://github.com/membrane/api-gateway/issues/4036)
