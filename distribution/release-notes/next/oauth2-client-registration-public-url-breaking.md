---
type: breaking
area: OAuth2
---
- `oauth2Resource2` with a dynamically registered client (`registration` in `membrane`) needs a `publicURL`, e.g. `publicURL: https://api.example.com`, and does not start without it. List all URLs under which users reach the API, separated by spaces, each including the base path of the API, if it has one, e.g. `https://api.example.com/shop`. Before, the base path was added automatically. The client is registered with these URLs once, on the first login. A configured `publicURL` was not registered before. With a configured `clientId`, no client is registered and no `publicURL` is needed. The requests to the discovery and the registration endpoint have a read timeout of 30 seconds, unless the `httpClientConfig` in `registration` sets a `soTimeout`.
