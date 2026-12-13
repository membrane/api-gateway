---
type: fix
area: HTTP Transport and Runtime
---
- A request line longer than the maximum line length is answered with `414 URI Too Long`, and a longer header line with `431 Request Header Fields Too Large`. Before, the connection was reset without a response. [#3382](https://github.com/membrane/api-gateway/issues/3382)
