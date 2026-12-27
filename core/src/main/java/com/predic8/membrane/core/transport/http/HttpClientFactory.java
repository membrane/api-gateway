/* Copyright 2022 predic8 GmbH, www.predic8.com

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

   http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License. */
package com.predic8.membrane.core.transport.http;

import com.predic8.membrane.core.transport.http.client.HttpClientConfiguration;
import com.predic8.membrane.core.util.TimerManager;

import javax.annotation.Nullable;
import java.util.HashMap;
import java.util.Objects;
import java.util.function.Function;

import static java.util.Objects.hash;

/**
 * Sharing the HttpClient instances has two benefits:
 * <ul>
 * <li>The HttpClient only uses one timer (connection closer).</li>
 * <li>The HttpClient only uses one connection pool.</li>
 * </ul>
 */
public class HttpClientFactory {
    @Nullable
    private final TimerManager timerManager;
    private final Function<HttpClientConfiguration, String> baseLocationResolver;
    private final HashMap<Config, HttpClient> clients = new HashMap<>();
    private boolean closed;

    public HttpClientFactory(@Nullable TimerManager timerManager) {
        this(timerManager, configuration -> null);
    }

    /**
     * @param baseLocationResolver provides the location against which the keystores of a configuration are resolved.
     *                             Only asked for configurations that do not have a base location yet.
     */
    public HttpClientFactory(@Nullable TimerManager timerManager, Function<HttpClientConfiguration, String> baseLocationResolver) {
        this.timerManager = timerManager;
        this.baseLocationResolver = baseLocationResolver;
    }

    public synchronized HttpClient createClient(@Nullable HttpClientConfiguration hcc) {
        if (closed)
            throw new IllegalStateException("HttpClientFactory is closed");
        // Spring sets the base location on the configuration, the YAML startup does not. Must be set before the
        // lookup, because it is part of equals(): the same relative keystore can be a different file.
        if (hcc != null && hcc.getBaseLocation() == null && usesSsl(hcc))
            hcc.setBaseLocation(baseLocationResolver.apply(hcc));
        Config config = new Config(hcc, timerManager);
        HttpClient hc = clients.get(config);
        if (hc != null)
            return hc;

        hc = new SharedHttpClient(hcc, timerManager);
        clients.put(config, hc);
        return hc;
    }

    private static boolean usesSsl(HttpClientConfiguration hcc) {
        return hcc.getSslParser() != null || (hcc.getProxy() != null && hcc.getProxy().getSslParser() != null);
    }

    /** Closes all shared clients when their owning router runtime stops. */
    public synchronized void closeAll() {
        closed = true;
        clients.values().forEach(HttpClient::closeImmediately);
        clients.clear();
    }

    /**
     * The factory owns the lifecycle of the clients it hands out: {@link #closeAll()} closes them. A consumer
     * calling {@link HttpClient#close()} must not stop the connection cleanup of a client that is still cached
     * and shared with other consumers.
     */
    private static class SharedHttpClient extends HttpClient {
        SharedHttpClient(@Nullable HttpClientConfiguration configuration, @Nullable TimerManager timerManager) {
            super(configuration, timerManager);
        }

        @Override
        public void close() {
            // Intentionally empty: the factory closes shared clients in closeAll().
        }
    }

    private static class Config {
        final HttpClientConfiguration httpClientConfiguration;
        final TimerManager timerManager;

        public Config(@Nullable HttpClientConfiguration httpClientConfiguration, @Nullable TimerManager timerManager) {
            this.httpClientConfiguration = httpClientConfiguration;
            this.timerManager = timerManager;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (o == null || getClass() != o.getClass()) return false;
            Config config = (Config) o;
            return Objects.equals(httpClientConfiguration, config.httpClientConfiguration)
                   && Objects.equals(timerManager, config.timerManager);
        }

        @Override
        public int hashCode() {
            return hash(httpClientConfiguration, timerManager);
        }
    }
}
