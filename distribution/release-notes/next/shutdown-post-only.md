---
type: improvement
area: Plugins
---
- `shutdown` only accepts POST requests and answers 202 Accepted. Other methods get 405, cross-origin requests from a browser get 403, and a request while a shutdown is already running or the router is not running gets 503 as Problem Details. Requests that start a shutdown and rejected cross-origin requests are logged with the client address. The reference documentation describes its use to stop one instance of a cluster.
