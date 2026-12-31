---
type: fix
area: HTTP Transport and Runtime
---
- With `retryInit: true`, removing or replacing an API while its initialization is retried no longer ends the retries. Before, all other inactive APIs stayed inactive until Membrane was restarted. [#4031](https://github.com/membrane/api-gateway/issues/4031)
