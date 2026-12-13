---
type: breaking
area: Configuration
---
- Proxy ids must be unique. Two proxies with the same `id` stop the gateway at startup. Before, two `api`s could share an id and the `apis.json` catalog made their entries unique. Give each proxy its own id.
- An id may only contain letters, digits and `-`, `.`, `_` and `~`. Other characters stop the gateway at startup. Before, the id of an `api` could contain any character, e.g. `orders/v1` or `Order API`. Change such ids, e.g. to `orders-v1`.
- In XML configurations, an `id` attribute on a proxy element other than `api`, e.g. `<serviceProxy id="...">`, was only a Spring bean id. It is now the proxy's id, so it has to be unique, may only contain the characters above, and is shown as the name when no `name` is set.
- A proxy with an `id` but no `name` is shown with its id instead of a name generated from host, port and path, e.g. in the `rule` label of the Prometheus metrics, in log messages and in the admin console. This also applies to `api`s that already had an id for the `apis.json` catalog. A name taken from an OpenAPI title, a WSDL service or a Kafka or JMS topic or queue still wins over the id. Update dashboards and alerts that select on the old name, or set `name`.
- Ids win over names when a proxy is looked up by reference: `internal://<x>` targets and resources, and the admin API (`/api/<x>`). This includes the ids `api`s already had for the `apis.json` catalog. If an id equals the name of another proxy, these references now reach the proxy with the id. Rename one of them.
- In the admin console, a proxy with an `id` is addressed by its id. A proxy without id and without port of its own, which happens in a servlet container (`war`) deployment, is now addressed as `<name>:*` instead of `<name>`, e.g. `/admin/service-proxy/show?name=Orders:*`. Update bookmarks and scripts that use these URLs.
