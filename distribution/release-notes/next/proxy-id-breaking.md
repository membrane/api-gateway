---
type: breaking
area: Configuration
---
- Proxy ids must be unique. Two proxies with the same `id` stop the gateway at startup. Before, two `api`s could share an id and the `apis.json` catalog made their entries unique. Give each proxy its own id.
- In XML configurations, an `id` attribute on a proxy element other than `api`, e.g. `<serviceProxy id="...">`, was only a Spring bean id. It is now the proxy's id, so it has to be unique and is shown as the name when no `name` is set.
- Ids win over names when a proxy is looked up by reference: `internal://<x>` targets and resources, and the admin API (`/api/<x>`). This includes the ids `api`s already had for the `apis.json` catalog. If an id equals the name of another proxy, these references now reach the proxy with the id. Rename one of them.
