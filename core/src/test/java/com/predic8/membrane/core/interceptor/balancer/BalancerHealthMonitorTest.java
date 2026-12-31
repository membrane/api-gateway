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
package com.predic8.membrane.core.interceptor.balancer;

import com.predic8.membrane.annot.beanregistry.BeanRegistry;
import com.predic8.membrane.core.proxies.ServiceProxy;
import com.predic8.membrane.core.proxies.ServiceProxyKey;
import com.predic8.membrane.core.router.DummyTestRouter;
import com.predic8.membrane.core.router.Router;
import com.predic8.membrane.core.transport.http.client.ConnectionConfiguration;
import com.predic8.membrane.core.util.TimerManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.EOFException;
import java.io.IOException;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.TimerTask;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static com.predic8.membrane.core.interceptor.balancer.BalancerHealthMonitor.getMaxCheckDuration;
import static com.predic8.membrane.core.interceptor.balancer.Node.Status.DOWN;
import static com.predic8.membrane.core.interceptor.balancer.Node.Status.TAKEOUT;
import static com.predic8.membrane.core.util.TimerTaskUtil.createTimerTask;
import static java.lang.System.nanoTime;
import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class BalancerHealthMonitorTest {

    private static final String OK_WITHOUT_BODY = "HTTP/1.1 200 OK\r\nContent-Length: 0\r\nConnection: close\r\n\r\n";

    private final TimerManager timerManager = new TimerManager();
    private final List<AutoCloseable> resources = new ArrayList<>();

    @AfterEach
    void tearDown() throws Exception {
        timerManager.shutdown();
        for (final var resource : resources)
            resource.close();
    }

    @Test
    void healthChecksAreScheduledWithConfiguredInterval() throws Exception {
        final var timerManager = new RecordingTimerManager();
        final var monitor = createMonitor(timerManager);
        monitor.setInterval(60_000);

        monitor.afterPropertiesSet();
        try {
            assertEquals(List.of(60_000L), timerManager.periods);
        } finally {
            monitor.destroy();
        }
    }

    @Test
    void nodeThatNeverAnswersHoldsUpNeitherOtherNodesNorTimerTasks() throws Exception {
        final var asked = new CountDownLatch(1);
        final var silent = new Backend(out -> {
            asked.countDown();
            sleepForever();
        });
        final var healthy = new Backend(out -> write(out, OK_WITHOUT_BODY));
        // No soTimeout: reading from the silent node has no limit of its own
        startMonitor(new ConnectionConfiguration(), silent.node, healthy.node);

        assertTrue(asked.await(5, SECONDS));
        final var checksSoFar = healthy.requests.get();
        final var timerRuns = new CountDownLatch(3);
        timerManager.schedulePeriodicTask(createTimerTask(timerRuns::countDown), 50, "test");

        assertTrue(timerRuns.await(5, SECONDS), "other timer tasks must still run");
        assertEventually(() -> healthy.requests.get() >= checksSoFar + 3, "the healthy node must still be checked");
        assertTrue(healthy.node.isUp());
        assertEquals(1, silent.requests.get(), "a node must not be checked again while a check is running");
    }

    @Test
    void nodeThatNeverCompletesItsHeaderIsDown() throws Exception {
        final var backend = new Backend(out -> {
            write(out, "HTTP/1.1 200 OK\r\n");
            repeatForever(out, "X-Filler: a\r\n", 100); // slow enough not to reach the limit for the number of fields
        });

        startMonitor(timeouts(300), backend.node);

        assertEventually(backend.node::isDown, "the check must end although each read gets data");
        // The status is updated again by the next check
        assertEventually(() -> backend.requests.get() > 1, "the node must be checked again");
    }

    @Test
    void bodyThatTricklesInForeverIsDown() throws Exception {
        final var backend = new Backend(out -> {
            write(out, "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n");
            repeatForever(out, "1\r\na\r\n", 20);
        });

        startMonitor(timeouts(300), backend.node);

        assertEventually(backend.node::isDown, "the check must end although each read gets data");
    }

    @Test
    void endlessBodyIsNotReadAndStatusCodeDecides() throws Exception {
        final var data = "a".repeat(0x1000);
        final var up = new Backend(out -> {
            write(out, "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n");
            repeatForever(out, "1000\r\n" + data + "\r\n", 0);
        });
        final var down = new Backend(out -> {
            write(out, "HTTP/1.1 500 Internal Server Error\r\nConnection: close\r\n\r\n");
            repeatForever(out, data, 0);
        });
        up.node.setStatus(DOWN);

        startMonitor(new ConnectionConfiguration(), up.node, down.node);

        assertEventually(up.node::isUp, "a 200 with an endless body is healthy");
        assertEventually(down.node::isDown, "a 500 with an endless body is not healthy");
        assertEventually(() -> up.closedByClient.get() > 0 && down.closedByClient.get() > 0,
                "the connection must be closed, as the rest of the body is still in it");
    }

    @Test
    void takenOutNodeKeepsItsStatus() throws Exception {
        final var healthy = new Backend(out -> write(out, OK_WITHOUT_BODY));
        final var failing = new Backend(out -> write(out, "HTTP/1.1 500 Internal Server Error\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"));
        healthy.node.setStatus(TAKEOUT);
        failing.node.setStatus(TAKEOUT);

        startMonitor(new ConnectionConfiguration(), healthy.node, failing.node);

        // A node is checked again only after the result of the previous check was handled
        assertEventually(() -> healthy.requests.get() > 1 && failing.requests.get() > 1, "the nodes must be checked");
        assertTrue(healthy.node.isTakeOut());
        assertTrue(failing.node.isTakeOut());
        assertTrue(healthy.node.canServeExistingSessions());
        assertFalse(failing.node.canServeExistingSessions());

        healthy.node.setStatus(DOWN);
        assertEventually(healthy.node::isUp, "the monitor must update the status again once the takeout has ended");
    }

    @Test
    void destroyEndsRunningChecksWithoutChangingTheStatus() throws Exception {
        final var backend = new Backend(out -> {
            write(out, "HTTP/1.1 200 OK\r\n");
            repeatForever(out, "X-Filler: a\r\n", 100); // slow enough not to reach the limit for the number of fields
        });
        final var monitor = startMonitor(new ConnectionConfiguration(), backend.node);
        assertEventually(() -> backend.requests.get() == 1, "the check must have started");

        monitor.destroy();

        assertEventually(() -> backend.closedByClient.get() == 1, "the running check must be ended");
        assertTrue(backend.node.isUp());
    }

    @Test
    void maxCheckDurationIsFinite() {
        assertEquals(20_000, getMaxCheckDuration(new ConnectionConfiguration()));

        final var configured = new ConnectionConfiguration();
        configured.setTimeout(2_000);
        configured.setSoTimeout(30_000);
        assertEquals(32_000, getMaxCheckDuration(configured));

        final var infinite = new ConnectionConfiguration();
        infinite.setTimeout(0);
        infinite.setSoTimeout(0);
        assertEquals(20_000, getMaxCheckDuration(infinite));
    }

    private BalancerHealthMonitor startMonitor(ConnectionConfiguration connection, Node... nodes) throws IOException {
        final var cluster = new Cluster();
        cluster.setNodes(List.of(nodes));
        final var balancer = new LoadBalancingInterceptor();
        balancer.setClusters(List.of(cluster));
        final var proxy = new ServiceProxy(new ServiceProxyKey(0), null, 0);
        proxy.getFlow().add(balancer);

        final var monitor = createMonitor(timerManager, proxy);
        monitor.getHttpClientConfig().setConnection(connection);
        monitor.setInterval(100);
        monitor.afterPropertiesSet();
        resources.addFirst(monitor::destroy);
        return monitor;
    }

    private static ConnectionConfiguration timeouts(int millis) {
        final var connection = new ConnectionConfiguration();
        connection.setTimeout(millis);
        connection.setSoTimeout(millis);
        return connection;
    }

    private static void assertEventually(BooleanSupplier condition, String message) throws InterruptedException {
        final var deadline = nanoTime() + SECONDS.toNanos(5);
        while (!condition.getAsBoolean()) {
            assertTrue(nanoTime() < deadline, message);
            Thread.sleep(10);
        }
    }

    private static void write(OutputStream out, String data) throws IOException {
        out.write(data.getBytes(US_ASCII));
        out.flush();
    }

    private static void repeatForever(OutputStream out, String data, long pauseMillis) throws IOException, InterruptedException {
        while (true) {
            write(out, data);
            Thread.sleep(pauseMillis);
        }
    }

    private static void sleepForever() throws InterruptedException {
        new CountDownLatch(1).await();
    }

    private static BalancerHealthMonitor createMonitor(TimerManager timerManager, ServiceProxy... proxies) throws IOException {
        final var router = new DummyTestRouter() {
            @Override
            public TimerManager getTimerManager() {
                return timerManager;
            }
        };
        for (final var proxy : proxies)
            router.add(proxy);
        final var registry = mock(BeanRegistry.class);
        when(registry.getBean(Router.class)).thenReturn(Optional.of(router));

        final var monitor = new BalancerHealthMonitor();
        monitor.setRegistry(registry);
        return monitor;
    }

    /**
     * Records the requested periods instead of scheduling, so no health check runs.
     */
    private static class RecordingTimerManager extends TimerManager {

        final List<Long> periods = new ArrayList<>();

        @Override
        public void schedulePeriodicTask(TimerTask task, long period, String title) {
            periods.add(period);
        }
    }

    @FunctionalInterface
    private interface Answer {
        void writeTo(OutputStream out) throws IOException, InterruptedException;
    }

    /**
     * Raw server for a node with a health URL. Answers one request per connection, also with responses that never end.
     */
    private class Backend implements AutoCloseable {

        final Node node;
        final AtomicInteger requests = new AtomicInteger();
        final AtomicInteger closedByClient = new AtomicInteger();

        private final ServerSocket serverSocket = new ServerSocket(0);
        private final Answer answer;

        Backend(Answer answer) throws IOException {
            this.answer = answer;
            node = new Node("localhost", serverSocket.getLocalPort());
            node.setHealthUrl("http://localhost:%d/health".formatted(serverSocket.getLocalPort()));
            resources.add(this);
            Thread.startVirtualThread(this::accept);
        }

        private void accept() {
            try {
                while (true) {
                    final var socket = serverSocket.accept();
                    Thread.startVirtualThread(() -> answer(socket));
                }
            } catch (IOException ignored) {
                // closed at the end of the test
            }
        }

        private void answer(Socket socket) {
            try (socket) {
                readRequestHeader(socket);
                requests.incrementAndGet();
                answer.writeTo(socket.getOutputStream());
            } catch (IOException e) {
                closedByClient.incrementAndGet();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }

        /**
         * Completely, as closing a socket with unread data resets the connection.
         */
        private static void readRequestHeader(Socket socket) throws IOException {
            final var header = new StringBuilder();
            while (header.indexOf("\r\n\r\n") == -1) {
                final var b = socket.getInputStream().read();
                if (b == -1)
                    throw new EOFException();
                header.append((char) b);
            }
        }

        @Override
        public void close() throws IOException {
            serverSocket.close();
        }
    }
}
