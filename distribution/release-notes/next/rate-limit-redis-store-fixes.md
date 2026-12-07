---
type: fix
area: Plugins
---
- `rateLimiter`: `Retry-After` and `X-RateLimit-Reset` round the time left up to whole seconds. Before, they could be a second too low, e.g. `Retry-After: 0` on a 429 while the period still had 100 ms left.
- `rateLimiter`: a `requestLimitDuration` below 1 ms, e.g. `PT0S`, is rejected at startup. Before, such a limiter never rejected a request.
- `redis`: the component now works in YAML configurations. Before, its connection pool was never created there, so `redisSessionManager` and `redisOriginalExchangeStore` failed at their first request.
- `redis`: a connection whose setup fails, e.g. a stale connection after a Redis restart, is returned to the pool. Before, every such failure used up one pooled connection until Membrane was restarted. The pool is now closed on shutdown.
