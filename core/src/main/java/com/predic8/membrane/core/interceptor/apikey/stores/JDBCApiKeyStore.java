/* Copyright 2012 predic8 GmbH, www.predic8.com

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

   http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License. */

package com.predic8.membrane.core.interceptor.apikey.stores;

import com.predic8.membrane.annot.*;
import com.predic8.membrane.core.router.*;
import com.predic8.membrane.core.util.*;
import com.predic8.membrane.core.util.jdbc.*;
import org.apache.commons.codec.digest.*;
import org.jetbrains.annotations.*;
import org.slf4j.*;

import java.sql.*;
import java.util.*;

import static org.apache.commons.codec.digest.MessageDigestAlgorithms.*;

/**
 * @description JDBC database store for API keys and their associated scopes.
 * Uses two tables:
 * <ul>
 *   <li><strong>Key table</strong>: contains the hashes of the API keys (one per row).</li>
 *   <li><strong>Scope table</strong>: maps the hashes to one or more scopes.</li>
 * </ul>
 * <p>
 * By default, both tables store the SHA-256 hash of a key as lowercase hex instead of the key itself. A key stored in
 * plaintext is then rejected. Use long random keys: short or guessable ones can be recovered from their hashes.
 * </p>
 * <p>
 * By default, the store will attempt to create the required tables at startup if they do not exist
 * (controlled by <code>autoCreate</code>).
 * </p>
 * @yaml <pre><code>
 * apiKey:
 *   stores:
 *     - databaseApiKeyStore:
 *         datasource: datasource
 *         autoCreate: true
 *         keyTable: api_keys
 *         scopeTable: api_scopes
 *         hashAlgorithm: sha256
 * </code></pre>
 * <p>See <a href="https://github.com/membrane/api-gateway/blob/master/distribution/tutorials/api-keys/40-API-Key-JDBC-Store.yaml">tutorials/api-keys/40-API-Key-JDBC-Store.yaml</a>.</p>
 * @topic 3. Security and Validation
 */
@MCElement(name = "databaseApiKeyStore")
public class JDBCApiKeyStore extends AbstractJdbcSupport implements ApiKeyStore {

    private static final Logger log = LoggerFactory.getLogger(JDBCApiKeyStore.class);

    private KeyTable keyTable;
    private ScopeTable scopeTable;
    private boolean autoCreate = true;
    private String hashAlgorithm = "sha256";

    /**
     * JCA name of the hash algorithm, or null if the keys are stored in plaintext. Written in init(), read-only
     * afterwards.
     */
    private String digestName;

    private static final String CREATE_SCOPE_TABLE = """
                CREATE TABLE %s (
                    apikey VARCHAR(255) NOT NULL REFERENCES %s (apikey),
                    scope  VARCHAR(255) NOT NULL
                )
            """;
    private static final String CREATE_KEY_TABLE = """
            CREATE TABLE %s (
                apikey VARCHAR(255) NOT NULL PRIMARY KEY
            )
            """;

    @Override
    public void init(Router router) {
        super.init(router);
        digestName = getDigestName(hashAlgorithm);
        if (digestName == null) {
            log.warn("databaseApiKeyStore: hashAlgorithm is plaintext. This is an insecure, backward compatible solution. To migrate to hashed keys, see databaseApiKeyStore in https://github.com/membrane/api-gateway/blob/master/docs/MIGRATION-GUIDE.md");
        }
        createTablesIfNotExist();
    }

    @Override
    public Optional<Set<String>> getScopes(String apiKey) throws UnauthorizedApiKeyException {
        try {
            final var storedKey = toStoredKey(apiKey);
            checkApiKey(storedKey);
            return fetchScopes(storedKey);
        } catch (Exception e) {
            throw new RuntimeException("Error while retrieving scopes for API key.", e);
        }
    }

    /**
     * @return the JCA name of the algorithm, or null if hashing is turned off
     */
    private static @Nullable String getDigestName(String hashAlgorithm) {
        return switch (hashAlgorithm.toLowerCase(Locale.ROOT)) {
            case "plaintext" -> null;
            case "sha256" -> SHA_256;
            case "sha384" -> SHA_384;
            case "sha512" -> SHA_512;
            default -> throw new ConfigurationException("databaseApiKeyStore: unknown hashAlgorithm '%s'. Use sha256, sha384, sha512 or plaintext.".formatted(hashAlgorithm));
        };
    }

    /**
     * The database stores only hashes of the keys. A fast hash is sufficient, because API keys are long and
     * random, unlike passwords. It must be unsalted, because the key is looked up by its hash.
     */
    private String toStoredKey(String apiKey) {
        if (digestName == null)
            return apiKey;
        // DigestUtils is not thread safe, so use a new instance for every call
        return new DigestUtils(digestName).digestAsHex(apiKey);
    }

    private void checkApiKey(String storedKey) throws Exception {
        try (Connection con = getDatasource().getConnection()) {
            try (PreparedStatement stmt = con.prepareStatement("SELECT * FROM %s WHERE apikey = ?".formatted(keyTable.getName()))) {
                stmt.setString(1, storedKey);
                try (ResultSet rs = stmt.executeQuery()) {
                    if (!rs.next()) {
                        throw new UnauthorizedApiKeyException();
                    }
                }
            }
        }
    }

    private @NotNull Optional<Set<String>> fetchScopes(String storedKey) throws SQLException {
        try (Connection con = getDatasource().getConnection()) {
            try (PreparedStatement stmt = con.prepareStatement("SELECT * FROM %s a,%s s WHERE a.apikey=s.apikey AND a.apikey = ?".formatted(keyTable.getName(), scopeTable.getName()))) {
                stmt.setString(1, storedKey);
                try (ResultSet rs = stmt.executeQuery()) {
                    Set<String> scopes = new HashSet<>();
                    while (rs.next()) {
                        scopes.add(rs.getString("scope"));
                    }
                    return Optional.of(scopes);
                }
            }
        }
    }

    private void createTablesIfNotExist() {
        if (!autoCreate) {
            return;
        }

        try (Connection connection = getDatasource().getConnection()) {
            if (!tableExists(connection, keyTable.getName())) {
                createKeyTable(connection);
            }
            if (!tableExists(connection, scopeTable.getName())) {
                createScopeTable(connection);
            }
        } catch (Exception e) {
            throw new ConfigurationException("Failed to create tables for API Keys %s and %s: ".formatted(keyTable.getName(), scopeTable.getName()), e);
        }
    }

    private void createKeyTable(Connection connection) throws SQLException {
        connection.createStatement().executeUpdate(CREATE_KEY_TABLE.formatted(keyTable.getName()));
    }

    private void createScopeTable(Connection connection) throws SQLException {
        connection.createStatement().executeUpdate(CREATE_SCOPE_TABLE.formatted(scopeTable.getName(), keyTable.getName()));
    }

    private boolean tableExists(Connection connection, String tableName) throws SQLException {
        try (ResultSet rs = connection.getMetaData().getTables(null, connection.getSchema(), "%", new String[]{"TABLE"})) {
            while (rs.next()) {
                if (tableName.equalsIgnoreCase(rs.getString("TABLE_NAME"))) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * @description The table containing the hashes of the API keys. Each row must define a unique <code>apikey</code>.
     */
    @MCChildElement(order = 0)
    public void setKeyTable(KeyTable keyTable) {
        this.keyTable = keyTable;
    }

    /**
     * @description The table mapping API keys to scopes. Each row links one <code>apikey</code>, the hash of the key, to one <code>scope</code>.
     */
    @MCChildElement(order = 1)
    public void setScopeTable(ScopeTable scopeTable) {
        this.scopeTable = scopeTable;
    }

    /**
     * @description Whether the required key/scope tables should be created automatically if they do not exist.
     * @default true
     * @example false
     */
    @MCAttribute
    public void setAutoCreate(boolean autoCreate) {
        this.autoCreate = autoCreate;
    }

    /**
     * @description Algorithm the API keys in the database are hashed with: <code>sha256</code>, <code>sha384</code> or
     * <code>sha512</code>. The <code>apikey</code> columns contain the hash of the UTF-8 encoded key in lowercase hex.
     * <code>plaintext</code> is an insecure, backward compatible solution: the columns then contain the keys themselves.
     * @default sha256
     * @example sha512
     */
    @MCAttribute
    public void setHashAlgorithm(String hashAlgorithm) {
        this.hashAlgorithm = hashAlgorithm;
    }

    public String getHashAlgorithm() {
        return hashAlgorithm;
    }

    public KeyTable getKeyTable() {
        return keyTable;
    }

    public ScopeTable getScopeTable() {
        return scopeTable;
    }

    public boolean isAutoCreate() {
        return autoCreate;
    }
}
