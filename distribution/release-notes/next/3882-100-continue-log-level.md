---
type: improvement
area: HTTP Transport and Runtime
---
- Requests with `Expect: 100-continue` no longer log the warning `requesting body`. The message is now logged at `debug` as `Sending 100 Continue to client` [#3882](https://github.com/membrane/api-gateway/pull/3882)
