---
type: fix
area: HTTP Transport and Runtime
---
- Exchange stores with `bodyExceedingMaxSizeStrategy: TRUNCATE` (the default) cut the copy they collect of a streamed body at exactly `maxBodySize`. Before, the chunk that crossed the limit was kept completely. [#4125](https://github.com/membrane/api-gateway/pull/4125)
