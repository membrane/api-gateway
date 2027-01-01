---
type: fix
area: Plugins
---
- `rest2Soap`, `soap2Rest` and `http2xml` accept a body with `]]>` that is neither XML nor JSON. Before, the generated XML was not well-formed.
