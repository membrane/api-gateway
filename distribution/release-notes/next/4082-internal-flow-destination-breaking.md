---
type: breaking
area: HTTP Transport and Runtime
---
- If the flow of an API that is called with `internal://` chooses another backend than the `target`, the request goes to that backend and no longer to the `target`. That applies to `destination`, `balancer`, a `rewriter` with `do: rewrite` and an absolute URL, `webSocket` with a `url`, and scripts that set the destinations. If the `target` is the right backend, remove that plugin or setting. [#4082](https://github.com/membrane/api-gateway/issues/4082)
