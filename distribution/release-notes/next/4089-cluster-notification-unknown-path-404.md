---
type: breaking
area: Plugins
---
- `clusterNotification`: unknown paths below `/clustermanager/` (such as `/clustermanager/foo` or a mistyped `/clustermanager/upp`) are now answered with `404` instead of continuing the flow or matching a command prefix. Paths outside `/clustermanager/` still continue to the next plugin or target. If an API with `clusterNotification` forwarded other paths under `/clustermanager/` to a target, move those endpoints outside `/clustermanager/`. [#4089](https://github.com/membrane/api-gateway/issues/4089)
