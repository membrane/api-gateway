---
type: feature
area: Configuration
---
- YAML `bean`: `value` of a property or constructor argument may now contain SpEL expressions such as `#{env.PORT ?: '8080'}`, like other YAML values. Unquoted numbers and booleans (`value: 8080`, `value: true`) are now accepted too; before, they were set as `null`. YAML rewrites unquoted numbers, so `value: 010` becomes `8` and `value: 1.10` becomes `1.1`: quote values whose exact text matters. [#3910](https://github.com/membrane/api-gateway/pull/3910)
