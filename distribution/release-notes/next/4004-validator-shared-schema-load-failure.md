---
type: fix
area: Plugins
---
- `validator`: when several APIs share a validator, e.g. as a component, and one of them cannot load the schema, the others keep validating with the schema they loaded. Before, if loading an XSD or JSON Schema failed, their messages were answered with `500` if the gateway kept running, e.g. with `retryInit` on or when the API was added at runtime.
