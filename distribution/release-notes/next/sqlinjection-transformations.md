---
type: fix
area: Plugins
---
- `sqlInjectionProtection` needs less CPU time for large values: comments are removed in a single pass, and each normalization of a value is computed once instead of once per rule. The detection is unchanged.
