---
type: breaking
area: Configuration
---
- Proxy ids must be unique. Two proxies with the same `id` stop the gateway at startup. Before, two `api`s could share an id and the `apis.json` catalog made their entries unique. Give each proxy its own id.
- In XML configurations, an `id` attribute on a proxy element other than `api`, e.g. `<serviceProxy id="...">`, was only a Spring bean id. It is now the proxy's id, so it has to be unique and is shown as the name when no `name` is set.
