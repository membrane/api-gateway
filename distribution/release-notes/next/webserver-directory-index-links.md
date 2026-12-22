---
type: fix
area: Plugins
---
- `webServer` with `generateIndex`: the links in the generated directory index are built from the request path only, without the query string. File names are encoded in the links and escaped in the page.
