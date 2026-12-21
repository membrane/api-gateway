---
type: fix
area: Plugins
---
- `sqlInjectionProtection` scans every value of a JSON body: each value of a key that occurs more than once in an object, and every top-level value of a body with several, e.g. JSON Lines. Before, only the last value of a repeated key and only the first top-level value were scanned.
