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

package com.predic8.membrane.core.interceptor.jms;

import com.predic8.membrane.annot.beanregistry.BeanLifecycleManager;
import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.http.Request;
import com.predic8.membrane.core.interceptor.jms.JmsConsumerExtension.Result;
import com.predic8.membrane.core.interceptor.AbstractInterceptor;
import com.predic8.membrane.core.interceptor.Outcome;
import com.predic8.membrane.core.interceptor.flow.ReturnInterceptor;
import com.predic8.membrane.core.openapi.serviceproxy.APIProxy;
import com.predic8.membrane.core.openapi.serviceproxy.APIProxyKey;
import com.predic8.membrane.core.proxies.InternalProxy;
import com.predic8.membrane.core.router.DefaultRouter;
import com.predic8.membrane.core.router.DummyTestRouter;
import com.predic8.membrane.core.router.Router;
import com.predic8.membrane.core.router.TestRouter;
import com.predic8.membrane.core.util.ConfigurationException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static com.predic8.membrane.core.exchange.ExchangeState.COMPLETED;
import static com.predic8.membrane.core.exchange.ExchangeState.FAILED;
import static com.predic8.membrane.core.http.Response.ok;
import static com.predic8.membrane.core.interceptor.Outcome.ABORT;
import static com.predic8.membrane.core.interceptor.Outcome.CONTINUE;
import static com.predic8.membrane.core.interceptor.jms.JmsConsumerExtension.Result.ACK;
import static com.predic8.membrane.core.interceptor.jms.JmsConsumerExtension.Result.ROLLBACK;
import static com.predic8.membrane.core.interceptor.jms.JmsProducerInterceptorTest.ARTEMIS;
import static com.predic8.membrane.core.router.YamlRouterBootstrap.loadIntoRouter;
import static com.predic8.membrane.test.TestAppender.captureLog;
import static org.junit.jupiter.api.Assertions.*;

class JmsConsumerProxyTest {

    private Router router;

    /**
     * Request the backend received last, written by the backend's request thread.
     */
    private volatile Request received;
    private volatile String receivedBody;

    @AfterEach
    void tearDown() {
        if (router != null)
            router.stop();
    }

    /**
     * Stands in for the Membrane JMS Extension and keeps the handler, so a test can deliver a message.
     */
    private static class StubConsumer implements JmsConsumerExtension {
        JmsConsumerExtension.MessageHandler handler;
        Map<String, String> properties;
        int apiVersion = API_VERSION;
        boolean stopped;

        @Override
        public int apiVersion() {
            return apiVersion;
        }

        @Override
        public void init(final Router router, final Map<String, String> properties) {
            this.properties = properties;
        }

        @Override
        public void start(final MessageHandler handler) {
            this.handler = handler;
        }

        @Override
        public void stop() {
            stopped = true;
        }
    }

    private static JmsConnection connection() {
        final var connection = new JmsConnection();
        connection.setConnectionFactory("org.apache.activemq.artemis.jms.client.ActiveMQConnectionFactory");
        return connection;
    }

    private static JmsConsumerProxy consumer(final StubConsumer stub, final String targetUrl) {
        final var proxy = new JmsConsumerProxy() {
            @Override
            JmsConsumerExtension createConsumer() {
                return stub;
            }
        };
        proxy.setConnection(connection());
        proxy.setQueue("orders");
        proxy.getTarget().setUrl(targetUrl);
        return proxy;
    }

    private APIProxy backend(final String path, final int status) {
        final var api = new APIProxy();
        api.setKey(new APIProxyKey(2000));
        api.getKey().setPath(path);
        api.getFlow().add(new AbstractInterceptor() {
            @Override
            public Outcome handleRequest(final Exchange exc) {
                received = exc.getRequest();
                receivedBody = exc.getRequest().getBodyAsStringDecoded();
                return CONTINUE;
            }
        });
        final var ret = new ReturnInterceptor();
        ret.setStatus(status);
        api.getFlow().add(ret);
        return api;
    }

    /**
     * Router with normal APIs on localhost:2000, /ok returns 200, /bad returns 400 and /fail returns 500.
     */
    private void startRouter(final JmsConsumerProxy consumer) throws Exception {
        router = new TestRouter();
        router.add(backend("/ok", 200));
        router.add(backend("/bad", 400));
        router.add(backend("/fail", 500));
        router.add(consumer);
        router.start();
    }

    /**
     * A message as the extension creates it, see {@link JmsConsumerExtension.MessageHandler}.
     */
    private static Exchange message() throws Exception {
        return Request.post("/").body("order").buildExchange();
    }

    private static DummyTestRouter dummyRouter() {
        return new DummyTestRouter();
    }

    @Test
    void deliversMessageThroughFlowToTarget() throws Exception {
        final var stub = new StubConsumer();
        final var consumer = consumer(stub, "http://localhost:2000/ok");
        consumer.getFlow().add(new AbstractInterceptor() {
            @Override
            public Outcome handleRequest(final Exchange exc) {
                exc.getRequest().getHeader().setValue("X-Source", "jms");
                return CONTINUE;
            }
        });
        startRouter(consumer);

        final var exc = message();
        assertEquals(ACK, stub.handler.handle(exc));

        assertEquals("/ok", received.getUri());
        assertEquals("jms", received.getHeader().getFirstValue("X-Source"));
        assertEquals("order", receivedBody);
    }

    @Test
    void flowWithoutTargetEndingWithReturnAcknowledges() throws Exception {
        final var stub = new StubConsumer();
        final var consumer = consumer(stub, null);
        consumer.getFlow().add(new ReturnInterceptor());
        startRouter(consumer);

        assertEquals(ACK, stub.handler.handle(message()));
    }

    /**
     * E.g. a script in an abort block that replaces the error with a 200.
     */
    @Test
    void abortedFlowWithSuccessStatusRollsBack() throws Exception {
        final var stub = new StubConsumer();
        final var consumer = consumer(stub, null);
        consumer.getFlow().add(new AbstractInterceptor() {
            @Override
            public Outcome handleRequest(final Exchange exc) {
                exc.setResponse(ok().build());
                return ABORT;
            }
        });
        startRouter(consumer);

        final var exc = message();
        assertEquals(ROLLBACK, stub.handler.handle(exc));
        assertEquals(200, exc.getResponse().getStatusCode());
        assertEquals("status 200, flow aborted", exc.getErrorMessage());
    }

    @Test
    void serverErrorOfTargetRollsBack() throws Exception {
        final var stub = new StubConsumer();
        startRouter(consumer(stub, "http://localhost:2000/fail"));

        assertEquals(ROLLBACK, stub.handler.handle(message()));
    }

    /**
     * Shows how close the message is to the broker's limit of deliveries and its dead-letter queue.
     */
    @Test
    void failedDeliveryLogsDeliveryCount() throws Exception {
        final var stub = new StubConsumer();
        startRouter(consumer(stub, "http://localhost:2000/fail"));
        final var exc = message();
        exc.setProperty(JmsConsumerExtension.JMS_PROPERTY, JmsMessageInfo.builder().deliveryCount(3).build());

        final var log = captureLog(() -> stub.handler.handle(exc));

        assertTrue(log.contains("failed with status 500 (delivery 3)"), log.getMessages().toString());
    }

    @Test
    void clientErrorOfTargetRollsBack() throws Exception {
        final var stub = new StubConsumer();
        startRouter(consumer(stub, "http://localhost:2000/bad"));

        assertEquals(ROLLBACK, stub.handler.handle(message()));
    }

    @Test
    void unreachableTargetRollsBack() throws Exception {
        final var stub = new StubConsumer();
        startRouter(consumer(stub, "http://localhost:2001/down"));

        assertEquals(ROLLBACK, stub.handler.handle(message()));
    }

    /**
     * The default name must not capture internal://orders: the consumer would route to itself.
     */
    @Test
    void defaultNameDoesNotHideInternalApiNamedLikeTheQueue() throws Exception {
        final var stub = new StubConsumer();
        final var consumer = consumer(stub, "internal://orders");

        final var internal = new InternalProxy();
        internal.setName("orders");
        internal.getFlow().add(new AbstractInterceptor() {
            @Override
            public Outcome handleRequest(final Exchange exc) {
                receivedBody = exc.getRequest().getBodyAsStringDecoded();
                return CONTINUE;
            }
        });
        final var ret = new ReturnInterceptor();
        ret.setStatus(200);
        internal.getFlow().add(ret);

        router = new TestRouter();
        router.add(consumer);
        router.add(internal);
        router.start();

        assertEquals(ACK, stub.handler.handle(message()));
        assertEquals("order", receivedBody);
        assertEquals("JMSConsumer: orders", consumer.getName());
    }

    /**
     * The consumer is stopped before the HTTP clients are closed, so a message received during shutdown still
     * reaches its target. Otherwise it would be rolled back, and the broker would redeliver it at once until it lands
     * in the dead-letter queue.
     */
    @Test
    void messageReceivedWhileRouterStopsReachesTarget() throws Exception {
        assertEquals(ACK, deliverWhileStopping(DefaultRouter::stop));
    }

    @Test
    void messageReceivedWhileRouterReloadsReachesTarget() throws Exception {
        assertEquals(ACK, deliverWhileStopping(DefaultRouter::stopRuntimeForReload));
    }

    /**
     * @return What the consumer returned for a message the extension received while it was being stopped
     */
    private Result deliverWhileStopping(final Consumer<DefaultRouter> stopRouter) throws Exception {
        final var result = new AtomicReference<Result>();
        final var exc = message();
        final var stub = new StubConsumer() {
            @Override
            public void stop() {
                if (handler != null && result.get() == null)
                    result.set(handler.handle(exc));
                super.stop();
            }
        };
        final var stoppingRouter = new DefaultRouter();
        try {
            stoppingRouter.add(backend("/ok", 200));
            final var consumer = consumer(stub, "http://localhost:2000/ok");
            stoppingRouter.add(consumer);
            // Like a consumer from YAML, which the bean registry stops when it is closed
            assertInstanceOf(BeanLifecycleManager.class, stoppingRouter.getRegistry())
                    .addPreDestroyCallback(consumer, JmsConsumerProxy.class.getMethod("destroy"));
            stoppingRouter.start();
            stopRouter.accept(stoppingRouter);
        } finally {
            stoppingRouter.stop();
        }
        assertTrue(stub.stopped);
        return result.get();
    }

    @Test
    void readsResponseAndCompletesExchange() throws Exception {
        final var stub = new StubConsumer();
        startRouter(consumer(stub, "http://localhost:2000/ok"));

        final var exc = message();
        assertEquals(ACK, stub.handler.handle(exc));

        assertTrue(exc.getResponse().getBody().isRead());
        assertEquals(COMPLETED, exc.getStatus());
    }

    @Test
    void readsResponseAndFailsExchangeOnErrorStatus() throws Exception {
        final var stub = new StubConsumer();
        startRouter(consumer(stub, "http://localhost:2000/fail"));

        final var exc = message();
        assertEquals(ROLLBACK, stub.handler.handle(exc));

        assertTrue(exc.getResponse().getBody().isRead());
        assertEquals(FAILED, exc.getStatus());
    }

    @Test
    void passesSettingsToExtension() {
        final var stub = new StubConsumer();
        final var consumer = consumer(stub, "http://localhost:2000/ok");
        consumer.getConnection().setUsername("membrane");
        consumer.setConcurrency(4);
        consumer.init(dummyRouter());

        assertEquals("org.apache.activemq.artemis.jms.client.ActiveMQConnectionFactory", stub.properties.get("connection.factory"));
        assertEquals("membrane", stub.properties.get("username"));
        assertEquals("orders", stub.properties.get("queue"));
        assertEquals("4", stub.properties.get("concurrency"));
        assertFalse(stub.properties.containsKey("topic"));
        assertFalse(stub.properties.containsKey("subscription"));
        assertNotNull(stub.handler);
    }

    @Test
    void topicWithSubscription() {
        final var stub = new StubConsumer();
        final var consumer = consumer(stub, "http://localhost:2000/ok");
        consumer.setQueue(null);
        consumer.setTopic("order-events");
        consumer.setSubscription("membrane");
        consumer.init(dummyRouter());

        assertEquals("order-events", stub.properties.get("topic"));
        assertEquals("membrane", stub.properties.get("subscription"));
        assertEquals("JMSConsumer: order-events", consumer.getName());
    }

    /**
     * Every session would receive its own copy of every message of the topic.
     */
    @Test
    void topicWithConcurrencyNeedsSubscription() {
        final var consumer = consumer(new StubConsumer(), "http://localhost:2000/ok");
        consumer.setQueue(null);
        consumer.setTopic("order-events");
        consumer.setConcurrency(2);

        assertThrows(ConfigurationException.class, () -> consumer.init(dummyRouter()));
    }

    @Test
    void subscriptionNeedsTopic() {
        final var consumer = consumer(new StubConsumer(), "http://localhost:2000/ok");
        consumer.setSubscription("membrane");

        assertThrows(ConfigurationException.class, () -> consumer.init(dummyRouter()));
    }

    @Test
    void queueXorTopic() {
        final var neither = consumer(new StubConsumer(), "http://localhost:2000/ok");
        neither.setQueue(null);
        assertThrows(ConfigurationException.class, () -> neither.init(dummyRouter()));

        final var both = consumer(new StubConsumer(), "http://localhost:2000/ok");
        both.setTopic("order-events");
        assertThrows(ConfigurationException.class, () -> both.init(dummyRouter()));
    }

    @Test
    void missingConnection() {
        final var consumer = consumer(new StubConsumer(), "http://localhost:2000/ok");
        consumer.setConnection(null);

        assertThrows(ConfigurationException.class, () -> consumer.init(dummyRouter()));
    }

    @Test
    void concurrencyMustBePositive() {
        final var consumer = consumer(new StubConsumer(), "http://localhost:2000/ok");
        consumer.setConcurrency(0);

        assertThrows(ConfigurationException.class, () -> consumer.init(dummyRouter()));
    }

    @Test
    void retryInitIsRejected() {
        final var stub = new StubConsumer();
        final var consumer = consumer(stub, "http://localhost:2000/ok");
        final var dummy = dummyRouter();
        dummy.getConfiguration().setRetryInit(true);

        // With retryInit the router catches the exception and keeps the API inactive
        consumer.init(dummy);

        assertFalse(consumer.isActive());
        assertTrue(consumer.getErrorState().contains("retryInit"), consumer.getErrorState());
        assertNull(stub.handler);
    }

    @Test
    void incompatibleExtensionVersionFailsOnStartup() {
        final var stub = new StubConsumer();
        stub.apiVersion = JmsConsumerExtension.API_VERSION + 1;
        final var consumer = consumer(stub, "http://localhost:2000/ok");

        final var e = assertThrows(ConfigurationException.class, () -> consumer.init(dummyRouter()));
        assertTrue(e.getMessage().contains("API version"));
        assertNull(stub.properties);
    }

    @Test
    void missingExtensionFailsOnStartup() {
        final var consumer = new JmsConsumerProxy();
        consumer.setConnection(connection());
        consumer.setQueue("orders");
        consumer.getTarget().setUrl("http://localhost:2000/ok");

        final var e = assertThrows(ConfigurationException.class, () -> consumer.init(dummyRouter()));
        assertTrue(e.getMessage().contains("JMS Extension"));
    }

    @Test
    void destroyStopsConsumer() {
        final var stub = new StubConsumer();
        final var consumer = consumer(stub, "http://localhost:2000/ok");
        consumer.init(dummyRouter());

        consumer.destroy();

        assertTrue(stub.stopped);
    }

    @Test
    void reInitStopsPreviousConsumer() {
        final var first = new StubConsumer();
        final var second = new StubConsumer();
        final var consumer = new JmsConsumerProxy() {
            private boolean firstCall = true;

            @Override
            JmsConsumerExtension createConsumer() {
                if (!firstCall)
                    return second;
                firstCall = false;
                return first;
            }
        };
        consumer.setConnection(connection());
        consumer.setQueue("orders");
        consumer.getTarget().setUrl("http://localhost:2000/ok");

        consumer.init(dummyRouter());
        consumer.init(dummyRouter());

        assertTrue(first.stopped);
        assertFalse(second.stopped);
    }

    @Test
    void yamlReferencedConnection(@TempDir final Path dir) throws Exception {
        final var config = dir.resolve("apis.yaml");
        Files.writeString(config, """
                components:
                  orderBroker:
                    jmsConnection:
                      connectionFactory: %s
                      username: alice
                      brokerURL: tcp://mq.example.com:61616
                ---
                jmsConsumer:
                  $ref: '#/components/orderBroker'
                  queue: orders
                  target:
                    url: https://orders.example.com/orders
                """.formatted(ARTEMIS));

        final var yamlRouter = new DefaultRouter();
        try {
            loadIntoRouter(yamlRouter, config.toString());
            final var consumer = assertInstanceOf(JmsConsumerProxy.class, yamlRouter.getRuleManager().getRules().getFirst());
            assertEquals("orders", consumer.getQueue());
            assertEquals(ARTEMIS, consumer.getConnection().getConnectionFactory());
            assertEquals("alice", consumer.getConnection().getUsername());
            assertEquals(Map.of("brokerURL", "tcp://mq.example.com:61616"), consumer.getConnection().getFactoryProperties());
        } finally {
            yamlRouter.stop();
        }
    }

    @Test
    void startupLabelWithDefaultName() {
        final var consumer = new JmsConsumerProxy();
        consumer.setQueue("orders");
        consumer.setName("JMSConsumer: orders");

        assertEquals("queue:orders", consumer.getStartupLabel());
    }
}
