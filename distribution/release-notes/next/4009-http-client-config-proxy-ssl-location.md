---
type: fix
area: Configuration
---
- `httpClientConfig`: Relative keystore, truststore, key and certificate locations in the `ssl` of a `proxy` are now resolved against the configuration file, like in every other `ssl`. If one of the files is not found there, Membrane resolves all locations of this `ssl` against the working directory, as before, and logs a deprecation warning [#4010](https://github.com/membrane/api-gateway/pull/4010)
- `ssl`: `#`, `?`, `[`, `]` and `:` in the file names of keystores, truststores, keys and certificates are now taken literally if the configuration file is given as a path and not as a `file:` URL. Before, `client#production.p12` was read as `client`, and `client[1].p12` stopped the startup [#4010](https://github.com/membrane/api-gateway/pull/4010)
