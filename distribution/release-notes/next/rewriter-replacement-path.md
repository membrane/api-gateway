---
type: fix
area: Plugins
---
- `rewriter`: a rewritten path always starts with `/`. Before, a `to` such as `$1` could give a path without it, and the call failed or did not go to the configured target.
- `rewriter`: a redirect whose `to` has an escaped character in the host, e.g. `https://api\.example\.com/$1`, works again. Before, every request got `400`.
