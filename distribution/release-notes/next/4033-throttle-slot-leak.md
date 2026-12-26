---
type: fix
area: Plugins
---
- `throttle`: every throttle gives back the slot it handed out. With two throttles in one flow, or the same one passed twice, only one slot was released per request, so a throttle with `maxThreads` ended up rejecting every request with 503.
