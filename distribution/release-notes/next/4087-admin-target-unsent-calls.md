---
type: fix
area: Admin Console
---
- Calls page and admin REST API (`/admin/rest/exchanges`): a call to an API without a target, which was never sent to a backend, now has no target. Before, the path and query of the request were shown as its target, and the Target filter listed each of them. [#4087](https://github.com/membrane/api-gateway/issues/4087)
