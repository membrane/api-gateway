---
type: fix
area: Plugins
---
- `cors`: The `Origin` the client has sent now decides about the CORS headers of the response, also when a later plugin, e.g. `headerFilter`, removes or changes the field. Before, the headers for an allowed origin were missing in this case, and `Access-Control-Allow-Origin` from the backend was passed on for an origin that is not allowed. For this, `cors` must be in the request flow before the plugin that changes `Origin`. A `cors` that is only in the `response` flow does not see the original value. [#4007](https://github.com/membrane/api-gateway/issues/4007)
