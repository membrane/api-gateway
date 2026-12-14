---
type: fix
area: TLS
---
- `clientAuth: want` now asks the client for a certificate. Before, the certificate was never requested, so an API with `want` never saw one.
- On a port with several certificates, and with `sslProxy`, a client certificate no longer fails the handshake with the default `endpointIdentificationAlgorithm`. Before, `clientAuth: need` there only worked with `endpointIdentificationAlgorithm: ""`.
