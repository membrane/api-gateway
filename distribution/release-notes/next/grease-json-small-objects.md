---
type: fix
area: Plugins
---
- `greaseJson`: messages containing JSON objects with fewer than two fields, e.g. `{"address": {}}`, are now processed. Before, shuffling the fields of such an object did not finish.
