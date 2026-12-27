---
type: fix
area: Plugins
---
- `balancerHealthMonitor`: a node that answers its health check slowly or not at all no longer holds up the checks of the other nodes and other periodic tasks, such as the JWKS refresh. All nodes are checked at the same time, and a node whose check does not complete in time is marked as down. The time allowed is the sum of `timeout` and `soTimeout` in `httpClientConfig`, with 10 seconds for each that is 0, so 20 seconds by default. At most 64 KB of the response body are read [#4032](https://github.com/membrane/api-gateway/issues/4032)
