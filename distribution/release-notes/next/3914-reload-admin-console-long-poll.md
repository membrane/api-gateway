---
type: fix
area: HTTP Transport and Runtime
---
- A reload or shutdown no longer hangs while the Calls page of the Admin Console is open. The page polls for new exchanges, and the request waited until a new exchange arrived. During a reload the ports are closed, so none could arrive, and the reload kept logging `Still waiting for running exchanges to finish`. The poll now returns after at most 25 seconds. Once `forceSocketCloseOnHotDeployAfter` has passed, request threads that are still running are interrupted, so a request that waits for something other than its connection ends as well.
