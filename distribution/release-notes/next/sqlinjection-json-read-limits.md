---
type: fix
area: Plugins
---
- `sqlInjection` rejects a JSON body that exceeds the JSON read limits (400 for requests, 502 for responses), as it does for a detection; with `onDetect: warn` it only logs. Before, such a body was scanned as plain text.
