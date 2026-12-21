---
type: breaking
area: OpenAPI
---
- OpenAPI security validation: the `security` of an operation now replaces the top-level `security` of the document, as the OpenAPI specification says, instead of being checked in addition to it. A request to an operation with its own `security` no longer has to meet the top-level requirements as well, and `security: []` on an operation makes it public. To keep a top-level requirement for such an operation, repeat it in the operation's `security`.
