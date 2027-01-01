---
type: breaking
area: Plugins
---
- `databaseApiKeyStore`: the key and scope tables have to contain hashes of the API keys instead of the keys themselves. Keys stored in plaintext are rejected with `403`. The hash is SHA-256 in lowercase hex by default; choose `sha384` or `sha512` with `hashAlgorithm`. Clients keep using their keys. `hashAlgorithm: plaintext` is an insecure, backward compatible solution that keeps the existing keys. It logs a warning at startup. To migrate without downtime, add the hashes next to the existing keys before the update, e.g. for PostgreSQL and the tables `key` and `scope`:

  ```sql
  BEGIN;
  INSERT INTO key (apikey) SELECT encode(sha256(convert_to(apikey, 'UTF8')), 'hex') FROM key;
  INSERT INTO scope (apikey, scope) SELECT encode(sha256(convert_to(apikey, 'UTF8')), 'hex'), scope FROM scope;
  COMMIT;
  ```

  Remove the plaintext keys as soon as all instances are updated and `hashAlgorithm: plaintext` is removed from every configuration, but not earlier: an instance that is not updated yet, or that uses `plaintext`, still compares the keys themselves. Without the plaintext keys it rejects all clients, and as long as it runs, it accepts the hashes as keys, too:

  ```sql
  BEGIN;
  DELETE FROM scope WHERE encode(sha256(convert_to(apikey, 'UTF8')), 'hex') IN (SELECT apikey FROM key);
  DELETE FROM key WHERE encode(sha256(convert_to(apikey, 'UTF8')), 'hex') IN (SELECT apikey FROM key);
  COMMIT;
  ```
