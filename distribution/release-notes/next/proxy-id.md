---
type: feature
area: Configuration
---
- Every proxy takes an `id`, not only `api`. It identifies the proxy in the admin console URLs, the admin API (`/api/{id}`, and an `id` field in `/apis`), internal routing (`internal://<id>`) and the `apis.json` catalog. A proxy without a `name` shows its id instead of a name generated from its key, e.g. in the startup log, metrics, traces and log messages.
