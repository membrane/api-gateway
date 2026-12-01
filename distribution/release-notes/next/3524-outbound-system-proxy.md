---
type: feature
area: HTTP Transport and Runtime
---
- `useSystemProxy: true` on `configuration` routes outgoing requests through the proxy set in the environment variables `HTTP_PROXY` and `HTTPS_PROXY`, and calls the hosts in `NO_PROXY` directly, as curl does. It applies to every HTTP client of the gateway unless its `httpClientConfig` has a `proxy`. It is off by default. When a proxy is set in the environment but not used, Membrane logs a hint at startup.
