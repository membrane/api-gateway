---
type: breaking
area: Plugins
---
- `shutdown` no longer reacts to GET or other methods than POST: use e.g. `curl -X POST` to trigger it.
