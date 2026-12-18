---
type: fix
area: HTTP Transport and Runtime
---
- A request with `NTLM` or `Negotiate` authorization keeps its backend connection for the client connection whatever the case of the scheme (RFC 9110 §11.1) and on any `Authorization` line, not only the first.
