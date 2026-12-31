---
type: breaking
area: HTTP Transport and Runtime
---
- An `internal` API with `ssl` in its `target` uses these settings now. If the backend does not support TLS, remove `ssl` from the `target`. Its keystore and truststore are loaded at startup now, so a wrong location or password that was not noticed before is an initialization error.
