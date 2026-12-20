---
type: breaking
area: Configuration
---
- A file location with a Windows drive letter needs a colon (or `|`) after the letter: `file:///C/foo` and `file://C/foo` now name the directory `/C/foo`, not `C:\foo`. Write `file:///C:/foo` (or `C:/foo`) instead. Locations with the colon, as Membrane itself writes them, are not affected. [#3941](https://github.com/membrane/api-gateway/issues/3941)
