---
type: security
area: Plugins
---
- `databaseApiKeyStore`: API keys are looked up by their hash, so the database no longer needs to contain usable keys. `hashAlgorithm` selects `sha256` (default), `sha384` or `sha512`. `plaintext` is an insecure, backward compatible solution.
