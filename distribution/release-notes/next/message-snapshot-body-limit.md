---
type: fix
area: Plugins
---
- `oauth2Resource2` now applies the body size limit of its original-exchange store (`maxBodySize`) to the request it keeps during login. Before, the limit had no effect and the whole body was stored.
