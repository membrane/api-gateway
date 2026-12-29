---
type: fix
area: Configuration
---
- An XML configuration now loads on Java 24 and newer without the JVM options from the start scripts, e.g. in the WAR, when `RouterCLI` is started directly or when an application loads it with `RouterXmlBootstrap`. Before, the startup failed with `JAXP00010003`. An application that loads the configuration with its own Spring context, e.g. `ClassPathXmlApplicationContext`, still needs the options [#4039](https://github.com/membrane/api-gateway/issues/4039)
