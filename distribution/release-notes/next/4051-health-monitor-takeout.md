---
type: fix
area: Plugins
---
- `balancerHealthMonitor`: a node that was taken out stays out until it is set to up or down in the admin console or with a cluster notification. It keeps its existing sessions, but if its health check fails, they move to another node. Before, the next health check set it to up or down again [#4051](https://github.com/membrane/api-gateway/pull/4051)
