---
type: breaking
area: Configuration
---
- YAML `bean`: a `value` containing `#{` is now evaluated as a SpEL expression. A literal value with `#{`, e.g. in a password, may now fail to parse or produce a different value. [#3910](https://github.com/membrane/api-gateway/pull/3910)
