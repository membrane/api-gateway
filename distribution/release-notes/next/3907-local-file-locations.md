---
type: fix
area: Configuration
---
- A `+` in a file name or directory in the configuration is a plus. Before, it was read as a space, so for example an XSD import of `a+b.xsd` or `membrane.sh -c my+apis.yaml` was not found. [#3907](https://github.com/membrane/api-gateway/issues/3907)
- `cache`: with a `file:` base location, e.g. `membrane.sh -c file:/opt/membrane/conf/apis.yaml`, the `fileStore` `dir` is created next to the configuration. Before, it was created below a directory named `file:` in the working directory. A `dir` that is not a local directory, e.g. under a `classpath:` configuration, is rejected at startup. A `%xx` escape in `dir` is decoded, like in every other location in the configuration.
- `login`: the startup check for `index.html` and the pages served look in the same directory. Before, a `+` in the directory name failed the check although the pages could be served, and a `%xx` escape passed the check but every page answered 404.
