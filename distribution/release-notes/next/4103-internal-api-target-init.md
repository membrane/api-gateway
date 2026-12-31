---
type: fix
area: HTTP Transport and Runtime
---
- The `target` of an `internal` API is initialized like the target of every other API, so its `ssl` settings are used for the calls to the backend.
