---
type: breaking
area: HTTP Transport and Runtime
---
- Exchange stores with `bodyExceedingMaxSizeStrategy: ERROR` reject a body as soon as it exceeds `maxBodySize` while it is read or streamed. Before, a body was accepted if only its last chunk crossed the limit. Bodies that a plugin has already read before the store sees the message are not checked, as before. Raise `maxBodySize` or use `TRUNCATE` if such bodies are expected. [#4125](https://github.com/membrane/api-gateway/pull/4125)
