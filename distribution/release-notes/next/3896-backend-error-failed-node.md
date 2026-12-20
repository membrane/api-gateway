---
type: fix
area: HTTP Transport and Runtime
---
- With several destinations, e.g. for load balancing or failover, the log messages and problem details for a backend that is not reachable, timed out, has an unknown host, or sent a response with invalid framing or an unsupported transfer coding now name the node that failed. Before, they named the first destination, even when the failure came from a later attempt on another node. The problem details for a connection error name that node instead of every destination [#3896](https://github.com/membrane/api-gateway/issues/3896)
