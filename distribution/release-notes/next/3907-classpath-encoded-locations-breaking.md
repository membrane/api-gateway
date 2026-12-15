---
type: breaking
area: Configuration
---
- A `classpath:` location is a URI, so a `%` followed by two hex digits in it is decoded: `classpath:/a%41.xsd` now loads `aA.xsd`. Write `%25` for a literal `%`. A `+` stays a plus. [#3907](https://github.com/membrane/api-gateway/issues/3907)
