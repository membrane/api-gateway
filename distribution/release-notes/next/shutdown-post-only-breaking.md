---
type: breaking
area: Plugins
---
- `shutdown` no longer reacts to GET or other methods than POST: use e.g. `curl -X POST` to trigger it. A Kubernetes `preStop` hook of type `httpGet` can only send GET and no longer works: use an `exec` hook that sends the POST request instead.
