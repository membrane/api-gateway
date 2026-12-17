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
package com.predic8.membrane.core.interceptor.session;

import org.junit.jupiter.api.*;

import com.predic8.membrane.core.http.Header;
import com.predic8.membrane.core.http.Request;
import com.predic8.membrane.core.proxies.ServiceProxy;
import com.predic8.membrane.core.proxies.ServiceProxyKey;
import com.predic8.membrane.core.util.RedisConnector;
import redis.clients.jedis.Jedis;
import redis.clients.jedis.params.GetExParams;

import java.util.*;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RedisSessionManagerTest {

    private static final String COOKIE = "SESSION-abc=true";

    /**
     * The session manager takes its issuer from the proxy of the first exchange.
     */
    private static final ServiceProxy PROXY = new ServiceProxy(new ServiceProxyKey("localhost", "*", ".*", 3001), "localhost", 80);

    private final List<String> refreshed = new ArrayList<>();

    /**
     * The TTL every write passes, {@link RedisSessionManager#KEEP_TTL} for one that keeps the expiry.
     */
    private final List<Integer> writtenTtls = new ArrayList<>();

    private final RedisSessionManager manager = new FakeSyncRedisSessionManager() {
        @Override
        Optional<String> readAndRefreshTtl(String key) {
            refreshed.add(key);
            return super.readAndRefreshTtl(key);
        }

        @Override
        boolean createIfAbsent(String key, String value, int ttlSeconds) {
            writtenTtls.add(ttlSeconds);
            return super.createIfAbsent(key, value, ttlSeconds);
        }

        @Override
        boolean compareAndSet(String key, Object version, String value, int ttlSeconds) {
            writtenTtls.add(ttlSeconds);
            return super.compareAndSet(key, version, value, ttlSeconds);
        }

        @Override
        void blindSet(String key, String value, int ttlSeconds) {
            writtenTtls.add(ttlSeconds);
            super.blindSet(key, value, ttlSeconds);
        }

        @Override
        boolean setIfPresent(String key, String value, int ttlSeconds) {
            writtenTtls.add(ttlSeconds);
            return super.setIfPresent(key, value, ttlSeconds);
        }
    };

    @Test
    void readRefreshesTtlByDefault() {
        manager.cookieValueToAttributes(COOKIE);

        assertEquals(List.of("SESSION-abc"), refreshed);
    }

    /**
     * With refresh on access switched off, a session must expire at its fixed time however often it is used.
     */
    @Test
    void readDoesNotRefreshTtlWhenRefreshIsDisabled() {
        manager.setTtlExpiryRefreshOnAccess(false);

        manager.cookieValueToAttributes(COOKIE);

        assertEquals(List.of(), refreshed);
    }

    /**
     * With refresh on access switched off, the response must not write an unchanged session back, since every
     * write resets the expiry.
     */
    @Test
    void responseDoesNotResetTtlOfUnchangedSessionWhenRefreshIsDisabled() throws Exception {
        manager.setTtlExpiryRefreshOnAccess(false);
        final var cookie = createSession();

        roundTrip(cookie, session -> {});

        assertEquals(List.of(), writtenTtls);
    }

    @Test
    void changedSessionKeepsItsTtlWhenRefreshIsDisabled() throws Exception {
        manager.setTtlExpiryRefreshOnAccess(false);
        final var cookie = createSession();

        roundTrip(cookie, session -> session.put("b", "2"));

        assertEquals(List.of(RedisSessionManager.KEEP_TTL), writtenTtls);
    }

    @Test
    void responseResetsTtlByDefault() throws Exception {
        final var cookie = createSession();

        roundTrip(cookie, session -> {});

        assertEquals(List.of((int) manager.getExpiresAfterSeconds()), writtenTtls);
    }

    /**
     * A session that expires while a request changes it must not be stored again: with refresh switched off, that
     * would extend it by a full TTL each time.
     */
    @Test
    void sessionThatExpiresDuringTheRequestIsNotRevived() throws Exception {
        manager.setTtlExpiryRefreshOnAccess(false);
        final var cookie = createSession();
        final var key = cookie.substring(0, cookie.indexOf('='));

        roundTrip(cookie, session -> {
            manager.delete(key); // the key expires after the read
            session.put("b", "2");
        });

        assertFalse(manager.exists(key));
        assertEquals(List.of(), writtenTtls);
    }

    /**
     * @return the Cookie header value of a new stored session
     */
    private String createSession() throws Exception {
        final var exc = Request.get("/").buildExchange();
        exc.setProxy(PROXY);
        manager.getSession(exc).put("a", "1");
        manager.postProcess(exc);
        assertEquals(List.of((int) manager.getExpiresAfterSeconds()), writtenTtls, "a new session gets the full expiry");
        writtenTtls.clear();
        final var setCookie = exc.getResponse().getHeader().getFirstValue(Header.SET_COOKIE);
        return setCookie.substring(0, setCookie.indexOf(';'));
    }

    private void roundTrip(String cookie, Consumer<Session> change) throws Exception {
        final var exc = Request.get("/").header(Header.COOKIE, cookie).buildExchange();
        exc.setProxy(PROXY);
        change.accept(manager.getSession(exc));
        manager.postProcess(exc);
    }

    /**
     * Reading a session must extend its life by the session manager's expiry, not by the connector's
     * connection timeout (#3779).
     */
    @Test
    void readRefreshesTtlToSessionExpiry() {
        final var jedis = mock(Jedis.class);
        final var connector = mock(RedisConnector.class);
        when(connector.getJedisWithDb()).thenReturn(jedis);

        final var manager = new RedisSessionManager();
        manager.setConnector(connector);
        manager.setExpiresAfterSeconds(60);

        manager.readAndRefreshTtl("session-key");

        verify(jedis).getEx("session-key", new GetExParams().ex(60));
    }
}
