---
type: feature
area: Configuration
---
- New command line option `--properties <file>` loads a properties file whose entries a YAML configuration can use as `#{props.name}`, or `#{props['db.url']}` for keys that are not identifiers. The option can be repeated; an entry in a later file overrides the same key in an earlier one. A missing key evaluates to `null`, so `#{props.name ?: 'default'}` sets a default. The files are read as UTF-8 at startup.
