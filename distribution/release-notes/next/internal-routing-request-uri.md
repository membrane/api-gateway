---
type: fix
area: HTTP Transport and Runtime
---
- A request to an `internal://` target keeps its query string and the percent-encoding of its path. Before, the query was dropped and the path was decoded, so for example `/a%20b?x=1` reached the internal API and its backend as `/a b`. Plugins in the flow of an internal API now see the encoded path with the query, like in every other API.
