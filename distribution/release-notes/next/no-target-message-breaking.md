---
type: breaking
area: HTTP Transport and Runtime
---
- An API without a `target` whose flow ends without a response answers with `500` instead of `400`. A `kafkaConsumer` configured this way no longer skips its messages but delivers them again, by default without limit. If its flow handles the message itself, e.g. with `kafkaProducer`, end the flow with `return`.
