---
type: breaking
area: HTTP Transport and Runtime
---
- An API whose flow ends without a response answers with `500` instead of `400` if it has no `target`, if the `url` or `host` of the `target` is empty, or if the flow sets a `destination` without a host. A `kafkaConsumer` configured this way no longer skips its messages but delivers them again, by default without limit. The same applies to a `kafkaConsumer` whose `target` is an `internal://` API without a `target` of its own. If the flow handles the message itself, e.g. with `kafkaProducer`, end it with `return`. With an `internal://` API, the `return` belongs at the end of the flow of that API.
