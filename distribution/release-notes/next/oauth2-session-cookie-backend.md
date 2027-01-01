---
type: fix
area: OAuth2
---
- `oauth2Resource2`, `requireAuth`: The session cookie of the gateway is removed from the request before it is forwarded to the backend, and so are the `_original_request_for_state_*` cookies of its pending logins. All other cookies are still forwarded.
