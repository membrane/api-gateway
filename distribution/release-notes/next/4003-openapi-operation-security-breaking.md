---
type: breaking
area: OpenAPI
---
- OpenAPI security validation: the `security` of an operation now replaces the top-level `security` of the document, as the OpenAPI specification says, instead of being checked in addition to it. A request to an operation with its own `security` no longer has to meet the top-level requirements as well, and `security: []` on an operation makes it public. To keep a top-level requirement for such an operation, add its schemes to every requirement object in the operation's `security`, merging the scopes of a scheme that is in both: with a top-level `[{bearer: []}]`, an operation's `[{apiKey: []}, {oauth: [read]}]` becomes `[{apiKey: [], bearer: []}, {oauth: [read], bearer: []}]`. Do not add the top-level requirement as an entry of its own: the entries of a `security` list are alternatives, so the request would pass with that requirement alone. If the top-level `security` has several entries, combine each of them with each entry of the operation.
