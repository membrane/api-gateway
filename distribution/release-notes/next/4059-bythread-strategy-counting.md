---
type: fix
area: Plugins
---
- `balancer`: `byThreadStrategy` counts the requests in progress per node correctly. Concurrent requests could exceed `maxNumberOfThreadsPerEndpoint`, aborted requests kept their slot until the node was permanently busy, and requests of an existing session released the slot of another request.
- `balancer`: with `byThreadStrategy` and no available node, a request is rejected at once instead of after all retries.
