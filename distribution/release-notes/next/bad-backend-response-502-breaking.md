---
type: breaking
area: HTTP Transport and Runtime
---
- A backend response whose body cannot be read, and a backend connection that is reset or closed before the response is complete, are reported with the problem type `https://membrane-api.io/problems/gateway`, like a backend that cannot be reached. Before, their type was `https://membrane-api.io/problems/internal`. Clients, dashboards and alerts that match on the type have to be updated. [#3739](https://github.com/membrane/api-gateway/issues/3739)
