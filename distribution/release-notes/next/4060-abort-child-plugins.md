---
type: fix
area: Plugins
---
- `chain`, `time` and the `flow` of an operation in `wsdl2openapi`: the plugins inside are now also informed when a later plugin aborts the flow or the backend cannot be reached. Before, `cors` in a `chain` did not add its header fields to the error response, and `throttle` with `maxThreads` did not give back its slot, so it ended up rejecting every request with 503. [#4060](https://github.com/membrane/api-gateway/issues/4060)
- `wsdl2openapi`: the same applies if the service answers with a SOAP fault or a message cannot be converted. `abortionReason` then holds the cause. [#4060](https://github.com/membrane/api-gateway/issues/4060)
