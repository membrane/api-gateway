---
type: breaking
area: HTTP Transport and Runtime
---
- A backend with an `http://` URL is always called without TLS. A `target` with `ssl` and a `url` that starts with `http://` is a configuration error now; before, TLS was used. Change the `url` to `https://`, or remove `ssl`. Also use `https://` if an API without own `ssl` is called with `internal://` and relies on the `ssl` of the calling API, or if an OpenAPI document has an `http://` server and the `target` has `ssl`; Membrane logs a warning at startup in this case. A `target` with `host` and `port` is not affected.
- OAuth2 client: if the authorization service or its `registration` has `ssl`, a call to an endpoint that starts with `http://` is rejected now; before, TLS was used. The endpoint can come from the discovery document of the authorization server. Use `https://` for the endpoint, or remove `ssl`. This also applies with `useJWTForClientAuth`. The `ssl` of the authorization service is now also used to load the discovery document and the keys from the `jwks_uri`, so its truststore has to trust these servers, too, and their URLs must not start with `http://`.
