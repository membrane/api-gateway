---
type: fix
area: OAuth2
---
- `oauth2Resource2` only continues the original request after the login if the browser returns it unchanged. Logins that are in progress during the upgrade have to be started again.
