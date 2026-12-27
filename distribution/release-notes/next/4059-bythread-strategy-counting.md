---
type: fix
area: Plugins
---
- Balancer: `byThreadStrategy` counts the requests in flight per node atomically, so concurrent requests cannot overshoot `maxNumberOfThreadsPerEndpoint`, and a request that leaves the balancer through an abort releases its slot instead of keeping the node at capacity.
