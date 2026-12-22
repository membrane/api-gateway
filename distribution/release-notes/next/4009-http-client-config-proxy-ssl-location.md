---
type: fix
area: Configuration
---
- `httpClientConfig`: Relative keystore, truststore, key and certificate locations in the `ssl` of a `proxy` are now resolved against the configuration file, like in every other `ssl`. If a file is not found there, Membrane still looks in the working directory and logs a deprecation warning [#4010](https://github.com/membrane/api-gateway/pull/4010)
