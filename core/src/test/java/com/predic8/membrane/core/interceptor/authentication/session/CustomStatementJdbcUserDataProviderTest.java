/* Copyright 2026 predic8 GmbH, www.predic8.com

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

   http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License. */
package com.predic8.membrane.core.interceptor.authentication.session;

import org.h2.jdbcx.*;
import org.junit.jupiter.api.*;

import javax.sql.*;
import java.sql.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.Mockito.*;

class CustomStatementJdbcUserDataProviderTest {

    private JdbcDataSource h2;
    private final List<Connection> connections = new ArrayList<>();
    private CustomStatementJdbcUserDataProvider provider;

    @BeforeEach
    void setUp() throws SQLException {
        h2 = new JdbcDataSource();
        h2.setURL("jdbc:h2:mem:customStatement;DB_CLOSE_DELAY=-1");
        h2.setUser("sa");
        h2.setPassword("");
        try (var con = h2.getConnection(); var stmt = con.createStatement()) {
            stmt.execute("CREATE TABLE users (username VARCHAR(50), password VARCHAR(50), role VARCHAR(50))");
            stmt.execute("INSERT INTO users VALUES ('alice', 'secret', 'admin')");
        }

        final var dataSource = mock(DataSource.class);
        when(dataSource.getConnection()).thenAnswer(invocation -> {
            final var con = mock(Connection.class, delegatesTo(h2.getConnection()));
            connections.add(con);
            return con;
        });

        provider = new CustomStatementJdbcUserDataProvider();
        provider.setDatasource(dataSource);
        provider.setCheckPasswordSql("SELECT role FROM users WHERE username = ? AND password = ?");
        provider.setSqlResultAttribute("role");
        provider.setUserNameAttribute("username");
    }

    @AfterEach
    void tearDown() throws SQLException {
        try (var con = h2.getConnection(); var stmt = con.createStatement()) {
            stmt.execute("DROP TABLE IF EXISTS users");
        }
    }

    @Test
    void validLogin() throws SQLException {
        final var result = provider.verify(Map.of("username", "alice", "password", "secret"));

        assertEquals("admin", result.get("role"));
        assertEquals("alice", result.get("username"));
        verify(connections.getFirst()).close();
    }

    /**
     * Every failed login used to leave its connection open, so unauthenticated clients could exhaust the pool.
     */
    @Test
    void failedLoginClosesTheConnection() throws SQLException {
        assertThrows(NoSuchElementException.class,
                () -> provider.verify(Map.of("username", "alice", "password", "wrong")));

        assertEquals(1, connections.size());
        verify(connections.getFirst()).close();
    }

    @Test
    void attributeNames() {
        assertEquals(Set.of("role", "username"), provider.getAttributeNames());
    }
}
