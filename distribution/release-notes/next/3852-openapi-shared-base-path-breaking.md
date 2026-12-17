---
type: breaking
area: OpenAPI
---
- An `api` with several OpenAPI documents fails to load with `Several OpenAPI Documents share the same path` when two of them are routed by the same base path. The base path is `rewrite.basePath` if set, otherwise the path of the server URL. Paths that differ only by duplicate slashes or path parameters, e.g. `/eu/ws/v1` and `/eu/ws//v1;x=1`, count as the same. Before, the document loaded later silently replaced the earlier one, so the earlier one received no requests. Give each document its own base path or place the documents into separate `api`s.
