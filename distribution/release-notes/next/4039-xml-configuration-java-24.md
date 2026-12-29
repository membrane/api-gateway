---
type: fix
area: Configuration
---
- An XML configuration now loads on Java 24 and newer without the JVM options from the start scripts, e.g. in the WAR, in an embedded router or when `RouterCLI` is started directly. Before, the startup failed with `JAXP00010003` [#4039](https://github.com/membrane/api-gateway/issues/4039)
