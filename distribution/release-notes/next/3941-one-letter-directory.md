---
type: fix
area: Configuration
---
- A file location whose top-level directory has a one-letter name, e.g. a `fileStore` `dir: /a/cache` or an XSD import of `file:/a/x.xsd`, is found again. Before, `/a/…` was read as the Windows drive `a:`, so on Linux and macOS the files were looked up and created in a directory named `a:\…` in the working directory. As a consequence, `file:///C/foo` names the directory `/C/foo`, not `C:\foo`; write `file:///C:/foo` for a Windows drive. [#3941](https://github.com/membrane/api-gateway/issues/3941)
