---
type: breaking
area: Plugins
---
- `apiKey`: if the plugin has its own `stores`, only these are used. Before, the stores defined under `components` (or as beans in XML) were added to them. List all stores the plugin should use under `stores`. A plugin without `stores` still uses all of the shared ones.
