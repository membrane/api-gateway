---
type: fix
area: HTTP Transport and Runtime
---
- With `internalRouting` in the flow of an API, the response and abort handlers of the internal API run only once. Before, they ran twice, and if the internal API used `internalRouting` itself, the client got no response.
