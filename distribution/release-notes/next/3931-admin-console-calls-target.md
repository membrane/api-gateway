---
type: breaking
area: Admin Console
---
- Calls page: the Server column is now called Target and shows scheme, host and port of the backend the request was sent to, including the node a load balancer or failover picked. Before, it showed only the host configured as the proxy's target. The details of a call show the full URL the request was sent to under Target. User name and password in the URL are not shown. The Target filter replaces the Server filter. The Protocol column was removed, Status Code is now called Status, Request Content-Type and Response Content-Type are now called Request and Response, and both Content-Length columns are now called Size [#3931](https://github.com/membrane/api-gateway/issues/3931)
- Admin console REST API (`/admin/rest/exchanges`): a call has a `target` field with scheme, host and port instead of `server` and `serverPort`, and the details of a call have a `targetUrl` field with the full URL. Calls can also be filtered and sorted by `target`; `server` still works. Update scripts that read these fields [#3931](https://github.com/membrane/api-gateway/issues/3931)
