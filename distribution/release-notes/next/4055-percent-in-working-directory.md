---
type: fix
area: Configuration
---
- Membrane now finds its configuration file if it is started from inside a directory whose name contains `%`, with a relative `-c` or `-t` and without an option. The same applies to the document of `oas -l` [#4055](https://github.com/membrane/api-gateway/issues/4055)
