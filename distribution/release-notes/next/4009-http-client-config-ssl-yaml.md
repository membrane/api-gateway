---
type: fix
area: Configuration
---
- `httpClientConfig`: `ssl` now works in YAML configurations. Membrane stopped at startup with `Cannot find keystores as base location is unknown`. Relative keystore and truststore locations are resolved against the configuration file that contains them [#4009](https://github.com/membrane/api-gateway/issues/4009)
