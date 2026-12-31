---
type: fix
area: Plugins
---
- `cors`: With `credentials: true`, `Access-Control-Allow-Credentials: true` is now sent to every allowed origin, also in the response to a preflight. Before, it was only sent if the request had a `Cookie` or `Authorization` field. Browsers never send these with a preflight, so they blocked calls with credentials that need one, e.g. a `POST` with JSON. They also blocked the response to a login without a cookie yet, unless the backend had set the field. [#4007](https://github.com/membrane/api-gateway/issues/4007)
