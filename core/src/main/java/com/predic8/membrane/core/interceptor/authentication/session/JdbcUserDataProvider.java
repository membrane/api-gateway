/*
 * Copyright 2017 predic8 GmbH, www.predic8.com
 *    Licensed under the Apache License, Version 2.0 (the "License");
 *    you may not use this file except in compliance with the License.
 *    You may obtain a copy of the License at
 *    http://www.apache.org/licenses/LICENSE-2.0
 *    Unless required by applicable law or agreed to in writing, software
 *    distributed under the License is distributed on an "AS IS" BASIS,
 *    WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *    See the License for the specific language governing permissions and
 *    limitations under the License.
 */

package com.predic8.membrane.core.interceptor.authentication.session;

import com.predic8.membrane.annot.MCAttribute;
import com.predic8.membrane.annot.MCElement;
import com.predic8.membrane.annot.Required;
import com.predic8.membrane.core.interceptor.authentication.SecurityUtils;
import com.predic8.membrane.core.router.Router;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

import static com.predic8.membrane.core.interceptor.authentication.SecurityUtils.verifyPassword;

@MCElement(name = "jdbcUserDataProvider")
public class JdbcUserDataProvider implements UserDataProvider {

    private static final Logger log = LoggerFactory.getLogger(JdbcUserDataProvider.class);

    private DataSource datasource;
    private String tableName;
    private String userColumnName;
    private String passwordColumnName;
    private Router router;

    /**
     * The attributes are the columns of the user table. verify() adds columns that were created later.
     */
    private final Set<String> columnNames = ConcurrentHashMap.newKeySet();
    private volatile boolean columnNamesRead;

    /**
     * Pause after a failed attempt to read the columns, so that not every request waits for a database that is down.
     */
    Duration retryDelay = Duration.ofSeconds(5);
    private volatile long nextAttempt = System.nanoTime();
    private final ReentrantLock attemptLock = new ReentrantLock();

    @Override
    public void init(Router router) {
        this.router = router;

        sanitizeUserInputs();
        getDatasourceIfNull();

        try {
            createTableIfNeeded();
        } catch (SQLException e) {
            log.warn("Error creating table.", e);
        }
    }

    /**
     * As we can't use prepared statement parameters for table- and columnnames so we have to sanitize the user input here.
     */
    private void sanitizeUserInputs() {
        if (tableName == null || userColumnName == null || passwordColumnName == null)
            throw new IllegalArgumentException("Table and column names must be set.");

        String identifierPattern = "^[A-Za-z0-9_]+$";
        if (!tableName.matches(identifierPattern)
            || !userColumnName.matches(identifierPattern)
            || !passwordColumnName.matches(identifierPattern)) {
            throw new IllegalArgumentException("Table/column names must be alphanumeric/underscore.");
        }
    }

    private void createTableIfNeeded() throws SQLException {

        try (Connection con = datasource.getConnection()) {
            // Checked up front: IF NOT EXISTS is not supported by e.g. SQL Server or Oracle before 23ai.
            if (tableExists(con)) {
                log.info("Table {} already exists.", tableName);
                return;
            }
            try (var statement = con.createStatement()) {
                statement.executeUpdate(getCreateTableSql());
            }
        }
    }

    private boolean tableExists(Connection con) throws SQLException {
        final var meta = con.getMetaData();
        // '_' is a wildcard in metadata name patterns
        final var pattern = storedIdentifier(meta, getTableName()).replace("_", meta.getSearchStringEscape() + "_");
        try (var rs = meta.getTables(con.getCatalog(), con.getSchema(), pattern, null)) {
            return rs.next();
        }
    }

    private static String storedIdentifier(DatabaseMetaData meta, String identifier) throws SQLException {
        if (meta.storesLowerCaseIdentifiers())
            return identifier.toLowerCase();
        if (meta.storesUpperCaseIdentifiers())
            return identifier.toUpperCase();
        return identifier;
    }

    /**
     * Restricted to SQL that every common database accepts: no auto-increment, boolean or unsized VARCHAR,
     * and no trailing semicolon, which Oracle's JDBC driver rejects.
     */
    private String getCreateTableSql() {
        return "CREATE TABLE %s (%s VARCHAR(255) NOT NULL PRIMARY KEY, %s VARCHAR(255) NOT NULL)".formatted(
                getTableName(), getUserColumnName(), getPasswordColumnName());
    }

    private void getDatasourceIfNull() {
        if (datasource != null)
            return;
        if (router.getRegistry() != null) {
            var ds = router.getRegistry().getBean(DataSource.class);
            if (ds.isPresent()) {
                datasource = ds.get();
                return;
            }
        }
        if (router.getBeanFactory() != null) {
            Map<String, DataSource> beans = router.getBeanFactory().getBeansOfType(DataSource.class);
            DataSource[] datasources = beans.values().toArray(new DataSource[0]);
            if (datasources.length > 0) {
                datasource = datasources[0];
                return;
            }
        }
        throw new RuntimeException("No datasource found - specify a DataSource bean in your Membrane configuration");
    }

    @Override
    public Map<String, String> verify(Map<String, String> postData) {
        String username = postData.get("username");
        if (username == null)
            throw new NoSuchElementException();

        String password = postData.get("password");
        if (password == null) throw new NoSuchElementException();

        SecurityUtils.requirePlaintextPasswordInput(password);

        Map<String, String> result = new HashMap<>();
        try (var con = datasource.getConnection();
             var preparedStatement = con.prepareStatement(createGetUsersSql())) {
            preparedStatement.setString(1, username);
            try (var rs = preparedStatement.executeQuery()) {
                var rsmd = rs.getMetaData();
                while (rs.next()) {
                    result.clear();
                    for (int i = 1; i <= rsmd.getColumnCount(); i++) {
                        columnNames.add(toAttributeName(rsmd, i));
                        var value = rs.getObject(i);
                        if (value != null) {
                            result.put(toAttributeName(rsmd, i), value.toString());
                        }
                    }
                    // Exit with first matching user. There might the two users with the same name.
                    if (username.equals(result.get(getUserColumnName().toLowerCase()))
                        && verifyPassword(password, result.get(getPasswordColumnName().toLowerCase()))) {
                        return result;
                    }
                }
            }
        } catch (SQLException e) {
            log.error(e.getMessage(), e);
        }
        throw new NoSuchElementException();
    }

    /**
     * Reads the columns on the first call. If that fails, calls fail immediately until the next attempt is due.
     */
    @Override
    public Set<String> getAttributeNames() {
        if (!columnNamesRead)
            attemptToReadColumnNames();
        return columnNames;
    }

    /**
     * Only one thread tries at a time. The others fail immediately instead of waiting for it.
     */
    private void attemptToReadColumnNames() {
        if (!attemptLock.tryLock())
            throw columnsNotKnownYet();
        try {
            if (columnNamesRead)
                return;
            if (System.nanoTime() - nextAttempt < 0)
                throw columnsNotKnownYet();
            try {
                readColumnNames();
                columnNamesRead = true;
            } catch (SQLException | RuntimeException e) {
                // After the failure, because it can take long until a connection attempt fails
                nextAttempt = System.nanoTime() + retryDelay.toNanos();
                log.warn("Cannot read the columns of the user table {}.", getTableName(), e);
                throw new IllegalStateException("Cannot read the columns of the user table %s.".formatted(getTableName()), e);
            }
        } finally {
            attemptLock.unlock();
        }
    }

    private IllegalStateException columnsNotKnownYet() {
        return new IllegalStateException("The columns of the user table %s are not known yet.".formatted(getTableName()));
    }

    private void readColumnNames() throws SQLException {
        try (final var con = datasource.getConnection();
             final var statement = con.createStatement();
             final var rs = statement.executeQuery("SELECT * FROM %s WHERE 1=0".formatted(getTableName()))) {
            final var rsmd = rs.getMetaData();
            for (int i = 1; i <= rsmd.getColumnCount(); i++)
                columnNames.add(toAttributeName(rsmd, i));
        }
    }

    private static String toAttributeName(ResultSetMetaData rsmd, int column) throws SQLException {
        return rsmd.getColumnName(column).toLowerCase();
    }

    private String createGetUsersSql() {
        return "SELECT * FROM %s WHERE %s=?".formatted(getTableName(), getUserColumnName());
    }

    public DataSource getDatasource() {
        return datasource;
    }

    @MCAttribute
    public void setDatasource(DataSource datasource) {
        this.datasource = datasource;
    }

    public String getTableName() {
        return tableName.toUpperCase();
    }

    @MCAttribute
    @Required
    public void setTableName(String tableName) {
        this.tableName = tableName;
    }

    public String getUserColumnName() {
        return userColumnName.toUpperCase();
    }

    @MCAttribute
    @Required
    public void setUserColumnName(String userColumnName) {
        this.userColumnName = userColumnName;
    }

    public String getPasswordColumnName() {
        return passwordColumnName.toUpperCase();
    }

    @MCAttribute
    @Required
    public void setPasswordColumnName(String passwordColumnName) {
        this.passwordColumnName = passwordColumnName;
    }

}