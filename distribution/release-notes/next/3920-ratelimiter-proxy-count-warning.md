---
type: improvement
area: Plugins
---
- `rateLimiter`: Membrane logs a warning at startup when `trustForwardedFor` is true and `trustedProxyCount` is 0 without a `trustedProxyList`. With 0, `X-Forwarded-For` is ignored, so behind a load balancer every request is counted under the load balancer's address. This catches configurations that still use the count from before the connecting proxy was included [#3920](https://github.com/membrane/api-gateway/issues/3920)
