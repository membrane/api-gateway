---
type: breaking
area: HTTP Transport and Runtime
---
- Exchange stores with `bodyExceedingMaxSizeStrategy: ERROR` reject every body longer than `maxBodySize`. Before, a body was accepted if only its last chunk crossed the limit. Raise `maxBodySize` or use `TRUNCATE` if such bodies are expected. [#4125](https://github.com/membrane/api-gateway/pull/4125)
