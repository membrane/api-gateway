---
type: fix
area: Plugins
---
- `jsonProtection`: `maxStringLength`, `maxDepth` and `maxKeyLength` can now be set above 20,000,000 characters, 1000 levels and 50,000 characters. Before, a higher value had no effect: requests over these sizes were rejected with `String value length (…) exceeds the maximum allowed (20000000, …)` or a similar message.
- `jsonProtection`: a number longer than 1000 digits is now reported with its line and column, like the other violations.
