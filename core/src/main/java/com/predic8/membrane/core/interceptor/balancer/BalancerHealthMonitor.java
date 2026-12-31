/* Copyright 2025 predic8 GmbH, www.predic8.com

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

import com.predic8.membrane.annot.MCAttribute;
import com.predic8.membrane.annot.MCChildElement;
import com.predic8.membrane.annot.MCElement;
import com.predic8.membrane.annot.beanregistry.BeanRegistry;
import com.predic8.membrane.annot.beanregistry.BeanRegistryAware;
import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.http.ReadingBodyException;
import com.predic8.membrane.core.interceptor.balancer.Node.Status;
import com.predic8.membrane.core.router.Router;
import com.predic8.membrane.core.transport.http.HttpClient;
import com.predic8.membrane.core.transport.http.client.ConnectionConfiguration;
import com.predic8.membrane.core.transport.http.client.HttpClientConfiguration;
import com.predic8.membrane.core.util.ConfigurationException;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationContextAware;

import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeoutException;

import static com.predic8.membrane.core.http.Request.get;
import static com.predic8.membrane.core.interceptor.balancer.BalancerUtil.collectClusters;
import static com.predic8.membrane.core.interceptor.balancer.Node.Status.DOWN;
import static com.predic8.membrane.core.interceptor.balancer.Node.Status.UP;
import static com.predic8.membrane.core.util.TimerTaskUtil.createTimerTask;
import static com.predic8.membrane.core.util.URLParamUtil.uriForLog;
import static com.predic8.membrane.core.util.text.TextUtil.escapeControlCharsForLog;
import static java.util.Collections.newSetFromMap;
import static java.util.Collections.synchronizedSet;
import static java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor;
import static java.util.concurrent.TimeUnit.MILLISECONDS;

/**
 * @description Health monitor for a {@link LoadBalancingInterceptor} {@link Cluster}.
 * Periodically checks the health of all clusters registered
 * on the router and updates each {@link Node}'s status accordingly.
 * When initialized, it schedules a task to call each {@link Node}'s health
 * endpoint and marks nodes as {@link Status#UP} or {@link Status#DOWN} based on the result:
 * If a health URL is configured for the node, it performs an HTTP request against that endpoint.
 * Otherwise, it performs a TCP check against the node's host and port.
 * This ensures the load balancer always has up-to-date status for routing decisions.
 * All nodes are checked at the same time, so a slow node does not delay the checks of the others. A node whose check
 * does not complete in time is marked as {@link Status#DOWN}. The time allowed is the sum of the connection timeout and
 * the socket timeout of the HTTP client configuration, with 10 seconds for each that is 0.
 * A node that was taken out keeps this status, whatever the result of its check, until it is set to up or down in the
 * admin console or with a cluster notification. It still serves its existing sessions. If its check fails, they move to
 * another node.
 * @example <a href="https://github.com/membrane/api-gateway/blob/master/distribution/tutorials/loadbalancing/40-Health-Monitor.yaml">health monitor tutorial</a>
 * @topic 4. Monitoring, Logging and Statistics
 */
@MCElement(name = "balancerHealthMonitor")
public class BalancerHealthMonitor implements ApplicationContextAware, BeanRegistryAware, InitializingBean, DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(BalancerHealthMonitor.class);
    public static final String BALANCER_HEALTH_MONITOR = "balancer-health-monitor";

    /**
     * Used for a timeout of 0, which means infinite.
     */
    private static final int DEFAULT_TIMEOUT = 10_000;

    /**
     * Only the status code matters. A body up to this length is read, so that the connection can be reused.
     */
    private static final int MAX_BODY_LENGTH = 64 * 1024;

    private Router router;
    private int interval = 10000;
    private HttpClient client;

    private HttpClientConfiguration httpClientConfig = new HttpClientConfiguration();

    private volatile boolean stopped;

    /**
     * Virtual threads, because interrupting them closes the socket they are blocked on. Interrupting a platform thread
     * would not end a check that waits for the node.
     */
    private final ExecutorService executor = newVirtualThreadPerTaskExecutor();

    /**
     * Nodes with a running check. By identity: nodes of different clusters can have the same host and port.
     */
    private final Set<Node> nodesBeingChecked = synchronizedSet(newSetFromMap(new IdentityHashMap<>()));

    private void init() {
        if (interval <= 0)
            throw new ConfigurationException("balancerHealthMonitor: 'interval' (ms) must be > 0");

        log.info("Starting HealthMonitor for load balancing with interval of {} ms", interval);

        httpClientConfig.getRetryHandler().setRetries(0); // Health check should never be retried.
        client = router.getHttpClientFactory().createClient(httpClientConfig);
        createScheduler();

        ConnectionConfiguration cc = httpClientConfig.getConnection();
        int soTimeout = cc.getSoTimeout();
        int timeout = cc.getTimeout();
        if (soTimeout > DEFAULT_TIMEOUT) {
            log.warn("Socket timeout is {} s. Keep timeout low so that a node that does not answer is detected quickly!", soTimeout / 1000);
        }
        if (timeout > DEFAULT_TIMEOUT) {
            log.warn("Connection timeout is {} s. Keep timeout low so that a node that cannot be reached is detected quickly!", timeout / 1000);
        }
    }

    /**
     * Runs on the timer thread of the router, so it only starts the checks and does not wait for them.
     */
    private final Runnable healthCheckTask = () -> {
        log.debug("Starting health check.");
        collectClusters(router).forEach(cluster -> {
            log.debug("Checking cluster '{}'", cluster.getName());
            cluster.getNodes().forEach(this::startCheck);
        });
    };

    private void startCheck(Node node) {
        // Synchronized with destroy(): the executor would reject the check, and the exception would end the timer
        synchronized (executor) {
            if (stopped)
                return;
            if (!nodesBeingChecked.add(node)) {
                log.debug("Previous check of node {}:{} is still running.", node.getHost(), node.getPort());
                return;
            }
            executor.execute(() -> updateStatus(node));
        }
    }

    private void updateStatus(Node node) {
        try {
            final var status = checkWithinTimeLimit(node);
            synchronized (executor) { // like destroy(), after which the status must not change
                if (!stopped)
                    node.reportHealth(status);
            }
        } catch (InterruptedException e) {
            log.debug("Health check of node {}:{} was stopped.", node.getHost(), node.getPort());
        } catch (RuntimeException | ExecutionException e) {
            if (!stopped)
                log.error("Health check of node {}:{} failed unexpectedly.", node.getHost(), node.getPort(), e);
        } finally {
            nodesBeingChecked.remove(node);
        }
    }

    private Status checkWithinTimeLimit(Node node) throws InterruptedException, ExecutionException {
        final var maxDuration = getMaxCheckDuration(httpClientConfig.getConnection());
        final var check = executor.submit(() -> isHealthy(node));
        try {
            return check.get(maxDuration, MILLISECONDS);
        } catch (TimeoutException e) {
            log.warn("Node {}:{} health check did not complete within {} ms", node.getHost(), node.getPort(), maxDuration);
            return DOWN;
        } finally {
            check.cancel(true); // no effect if the check is complete
        }
    }

    /**
     * The timeouts limit only connecting and each single read. Together they are also the limit for the whole check.
     */
    static long getMaxCheckDuration(ConnectionConfiguration connection) {
        return (long) timeoutOrDefault(connection.getTimeout()) + timeoutOrDefault(connection.getSoTimeout());
    }

    private static int timeoutOrDefault(int timeout) {
        return timeout > 0 ? timeout : DEFAULT_TIMEOUT;
    }

    private void createScheduler() {
        router.getTimerManager().schedulePeriodicTask(createTimerTask(healthCheckTask), interval, BALANCER_HEALTH_MONITOR);
    }

    private Status isHealthy(Node node) {
        String healthUrl = node.getHealthUrl();
        if (healthUrl != null) {
            try {
                return getStatus(node, doCall(healthUrl));
            } catch (InterruptedException e) {
                // Thrown while waiting for an HTTP/2 response. The check was cancelled, so nobody uses the result.
                Thread.currentThread().interrupt();
                return DOWN;
            } catch (Exception e) {
                logFailure("Calling health endpoint failed: {}, {}", uriForLog(healthUrl), escapeControlCharsForLog(e.getMessage()));
                return DOWN;
            }
        }
        return tcpHealthy(node);
    }

    private Status tcpHealthy(Node node) {
        final String host = node.getHost();
        final int port = node.getPort();

        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(host, port), httpClientConfig.getConnection().getTimeout());
            log.debug("Node {}:{} is healthy", node.getHost(), node.getPort());
            return UP;
        } catch (Exception e) {
            logFailure("TCP health check failed for {}:{} - {}", host, port, e.getMessage());
            return DOWN;
        }
    }

    /**
     * An interrupted check fails because its socket was closed. That it took too long is already logged, and that the
     * monitor was stopped is no problem of the node.
     */
    private static void logFailure(String message, Object... arguments) {
        if (!Thread.currentThread().isInterrupted())
            log.warn(message, arguments);
    }

    private static Status getStatus(Node node, Exchange exc) {
        if (exc.getResponse() == null)
            return DOWN;
        try {
            // The connection is closed if the body is longer
            exc.getResponse().getBody().readUpTo(MAX_BODY_LENGTH);
        } catch (ReadingBodyException e) {
            log.debug("Calling health endpoint failed: {} {}", exc, e.getMessage());
            return DOWN;
        }
        int status = exc.getResponse().getStatusCode();
        if (status >= 300) {
            log.warn("Node {}:{} health check failed with HTTP {} status code", node.getHost(), node.getPort(), status);
            return DOWN;
        }
        log.debug("Node {}:{} is healthy (HTTP {})", node.getHost(), node.getPort(), status);
        return UP;
    }

    private Exchange doCall(String url) throws Exception {
        Exchange exc = get(url).buildExchange();
        client.call(exc);
        return exc;
    }

    private static @NotNull String getUrl(String host, int port) {
        return "http://" + host + ":" + port + "/";
    }

    @Override
    public void setApplicationContext(ApplicationContext applicationContext) throws BeansException {
        this.router = applicationContext.getBean(Router.class);
    }

    @Override
    public void setRegistry(BeanRegistry registry) {
        this.router = registry.getBean(Router.class).orElseThrow();
    }

    @PostConstruct
    @Override
    public void afterPropertiesSet() {
        init();
    }

    @PreDestroy
    @Override
    public void destroy() {
        synchronized (executor) {
            stopped = true;
            executor.shutdownNow();
        }
        if (client != null) {
            try {
                client.close();
            } catch (Exception e) {
                log.debug("Closing HttpClient failed: {}", e.getMessage());
            }
        }
    }

    /**
     * @param interval the interval between health checks, in milliseconds
     * @description Sets the health check interval (in milliseconds). The first check runs one interval after startup.
     * @example 30000
     * @default 10000
     */
    @MCAttribute
    public void setInterval(int interval) {
        this.interval = interval;
    }

    /**
     * @return current health check interval in milliseconds
     */
    public int getInterval() {
        return interval;
    }

    /**
     * @return the HTTP client configuration used to construct the {@link HttpClient}
     */
    public HttpClientConfiguration getHttpClientConfig() {
        return httpClientConfig;
    }

    /**
     * @see Router#getHttpClientFactory()
     * @see HttpClientConfiguration
     *
     * @description Optional HTTP client configuration for health probes (e.g., timeouts, TLS).
     * If provided, it is used when creating the {@link HttpClient} via the router's client factory.
     * The connection timeout and the socket timeout together also limit how long a check may take.
     */
    @MCChildElement
    public void setHttpClientConfig(HttpClientConfiguration httpClientConfig) {
        this.httpClientConfig = httpClientConfig;
    }

}
