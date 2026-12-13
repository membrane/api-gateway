---
type: fix
area: Routing and URI Templates
---
- Resources loaded from `internal://<proxy>/...`, e.g. a schema or WSDL that an internal API serves, are found when the proxy's name or id is not a valid host name, e.g. `order_api`. Before, loading failed with a `NullPointerException`.
