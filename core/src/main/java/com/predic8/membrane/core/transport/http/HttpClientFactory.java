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
import com.predic8.membrane.core.transport.http.client.SystemProxy;
import com.predic8.membrane.core.util.TimerManager;

import javax.annotation.Nullable;
import java.util.HashMap;
import java.util.Objects;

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
    private final HashMap<Config, HttpClient> clients = new HashMap<>();
    private boolean closed;
    private @Nullable SystemProxy systemProxy;

    public HttpClientFactory(@Nullable TimerManager timerManager) {
        this.timerManager = timerManager;
    }

    public synchronized HttpClient createClient(@Nullable HttpClientConfiguration hcc) {
        if (closed)
            throw new IllegalStateException("HttpClientFactory is closed");
        Config config = new Config(hcc, timerManager, systemProxy);
        HttpClient hc = clients.get(config);
        if (hc != null)
            return hc;

        hc = new SharedHttpClient(hcc, timerManager, systemProxy);
        clients.put(config, hc);
        return hc;
    }

    /**
     * @param systemProxy used by the clients created afterwards whose configuration has no <code>proxy</code>
     */
    public synchronized void setSystemProxy(@Nullable SystemProxy systemProxy) {
        this.systemProxy = systemProxy;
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
        SharedHttpClient(@Nullable HttpClientConfiguration configuration, @Nullable TimerManager timerManager, @Nullable SystemProxy systemProxy) {
            super(configuration, timerManager, systemProxy);
        }

        @Override
        public void close() {
            // Intentionally empty: the factory closes shared clients in closeAll().
        }
    }

    private static class Config {
        final HttpClientConfiguration httpClientConfiguration;
        final TimerManager timerManager;
        // Clients created before the system proxy was set must not be handed out afterwards.
        final SystemProxy systemProxy;

        public Config(@Nullable HttpClientConfiguration httpClientConfiguration, @Nullable TimerManager timerManager, @Nullable SystemProxy systemProxy) {
            this.httpClientConfiguration = httpClientConfiguration;
            this.timerManager = timerManager;
            this.systemProxy = systemProxy;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (o == null || getClass() != o.getClass()) return false;
            Config config = (Config) o;
            return Objects.equals(httpClientConfiguration, config.httpClientConfiguration)
                   && Objects.equals(timerManager, config.timerManager)
                   && systemProxy == config.systemProxy;
        }

        @Override
        public int hashCode() {
            return hash(httpClientConfiguration, timerManager, systemProxy);
        }
    }
}
