---
type: breaking
area: HTTP Transport and Runtime
---
- A backend with an `http://` URL is always called without TLS. A `target` with `ssl` and a `url` that starts with `http://` is a configuration error now; before, TLS was used. Change the `url` to `https://`, or remove `ssl`. Also use `https://` if an API without own `ssl` is called with `internal://` and relies on the `ssl` of the calling API, or if an OpenAPI document has an `http://` server and the `target` has `ssl`. A `target` with `host` and `port` is not affected.
