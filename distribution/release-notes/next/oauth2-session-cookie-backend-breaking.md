---
type: breaking
area: OAuth2
---
- `oauth2Resource2` and `requireAuth` no longer forward the session cookie of the gateway to the backend. If the backend is another Membrane that shares the session, e.g. through the same `redisSessionManager` or `jwtSessionManager` key, it does not see the login any more. Pass the access token with `appendAccessTokenToRequest: true` instead. The `_original_request_for_state_*` cookies are not forwarded either, so a Membrane behind it that has its own OAuth2 login needs `sessionOriginalExchangeStore` instead of the default store.
