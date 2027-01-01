---
type: fix
area: HTTP Transport and Runtime
---
- A destination whose query directly follows the host, e.g. `http://api.example.com?q=1`, is called. Before, the query was taken for a part of the host name, and the call failed with an unknown host.
