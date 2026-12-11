---
type: fix
area: Plugins
---
- `validator`: a relative `location` in `schemaMappings` is resolved against the configuration file that declares it, like `jsonSchema`. Mappings, or single mapping entries, shared as a component in an included file resolve against that file. Before, it was resolved against the working directory, so Membrane stopped at startup when it was not started from the folder of its configuration. Absolute paths, URLs and other locations with a scheme, like `catalog:animal` for a custom resolver, are kept as they are.
- A relative path with a space, or a `kubernetes:` location, no longer stops Membrane at startup when it is resolved against the configuration file. This affects `schemaMappings`, `jsonSchema`, `schema`, `wsdl` and other locations in a configuration.
- A location with a percent-encoded character, such as `animal%2Btype.json` for the file `animal+type.json`, is decoded once when it is resolved against the configuration file. Before, it was decoded twice on Linux and macOS, so the file was not found. This affects the same locations.
