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

import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.interceptor.AbstractInterceptor;
import com.predic8.membrane.core.interceptor.FlowController;
import com.predic8.membrane.core.interceptor.Outcome;
import com.predic8.membrane.core.router.DummyTestRouter;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static com.predic8.membrane.core.http.Request.get;
import static com.predic8.membrane.core.interceptor.Outcome.ABORT;
import static com.predic8.membrane.core.interceptor.Outcome.CONTINUE;
import static com.predic8.membrane.core.interceptor.Outcome.RETURN;
import static com.predic8.membrane.core.interceptor.balancer.LoadBalancingInterceptor.DISPATCHED_NODE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class ByThreadStrategyTest {

	/**
	 * done() must decrement the same host:port counter that dispatch() incremented, otherwise the node stays at
	 * capacity forever and dispatch() eventually fails with "All available servers are busy."
	 */
	@Test
	void releasesSlotOnDoneSoNodeIsReusable() throws Exception {
		var node = new Node("localhost", 2000);
		var cluster = new Cluster();
		cluster.setNodes(List.of(node));

		var lb = new LoadBalancingInterceptor();
		lb.setClusters(List.of(cluster));

		var strategy = new ByThreadStrategy();
		strategy.setMaxNumberOfThreadsPerEndpoint(1);
		strategy.setRetryTimeOnBusy(1);

		// take the node's only slot
		var first = new Exchange(null);
		assertSame(node, strategy.dispatch(lb, first));

		// the balancer records the dispatched node and sets the original request URI; then the request completes
		first.setProperty(DISPATCHED_NODE, node);
		first.setOriginalRequestUri("http://localhost:2000/");
		strategy.done(first);

		// the slot must be free again
		assertSame(node, strategy.dispatch(lb, new Exchange(null)));
	}

	@Test
	void handleAbortReleasesSlotAndToleratesNoDispatchedNode() throws Exception {
		var node = new Node("localhost", 2000);
		var cluster = new Cluster();
		cluster.setNodes(List.of(node));

		var strategy = new ByThreadStrategy();
		strategy.setMaxNumberOfThreadsPerEndpoint(1);
		strategy.setRetryTimeOnBusy(1);

		var lb = new LoadBalancingInterceptor();
		lb.setClusters(List.of(cluster));
		lb.setDispatchingStrategy(strategy);

		// an abort without a dispatched node must not free another request's slot
		var first = new Exchange(null);
		assertSame(node, strategy.dispatch(lb, first));
		first.setProperty(DISPATCHED_NODE, node);
		lb.handleAbort(new Exchange(null));

		// the held slot must still be reserved after the unrelated abort
		assertThrows(RuntimeException.class, () -> strategy.dispatch(lb, new Exchange(null)));

		// a session-reused request carries the dispatched node but owns no
		// reservation, so aborting it must not free the first request's slot either
		var sessionReuse = new Exchange(null);
		sessionReuse.setProperty(DISPATCHED_NODE, node);
		lb.handleAbort(sessionReuse);
		assertThrows(RuntimeException.class, () -> strategy.dispatch(lb, new Exchange(null)));

		// the aborted request releases its slot, so the node is reusable
		lb.handleAbort(first);
		assertSame(node, strategy.dispatch(lb, new Exchange(null)));
	}

	@Test
	void twoStrategiesDispatchingSameExchangeEachReleaseTheirOwnSlot() throws Exception {
		var node = new Node("localhost", 2000);
		var cluster = new Cluster();
		cluster.setNodes(List.of(node));

		var lb = new LoadBalancingInterceptor();
		lb.setClusters(List.of(cluster));

		var first = new ByThreadStrategy();
		first.setMaxNumberOfThreadsPerEndpoint(1);
		first.setRetryTimeOnBusy(1);
		var second = new ByThreadStrategy();
		second.setMaxNumberOfThreadsPerEndpoint(1);
		second.setRetryTimeOnBusy(1);

		// both balancers dispatch the same exchange to the same node
		var exc = new Exchange(null);
		assertSame(node, first.dispatch(lb, exc));
		assertSame(node, second.dispatch(lb, exc));

		// each done() releases only its own strategy's slot
		second.done(exc);
		assertSame(node, second.dispatch(lb, new Exchange(null)));
		assertThrows(RuntimeException.class, () -> first.dispatch(lb, new Exchange(null)));

		first.done(exc);
		assertSame(node, first.dispatch(lb, new Exchange(null)));

		// extra done() calls do not release slots owned by other requests
		first.done(exc);
		second.done(exc);
		assertThrows(RuntimeException.class, () -> first.dispatch(lb, new Exchange(null)));
		assertThrows(RuntimeException.class, () -> second.dispatch(lb, new Exchange(null)));
	}

	@Test
	void concurrentDispatchNeverExceedsCapAndDoneReleasesAll() throws Exception {
		var node = new Node("localhost", 2000);
		var cluster = new Cluster();
		cluster.setNodes(List.of(node));

		var lb = new LoadBalancingInterceptor();
		lb.setClusters(List.of(cluster));

		var strategy = new ByThreadStrategy();
		strategy.setMaxNumberOfThreadsPerEndpoint(10);
		strategy.setRetryTimeOnBusy(1);

		var attempts = 50;
		var admitted = new AtomicInteger();
		var admittedExchanges = new ConcurrentLinkedQueue<Exchange>();
		var start = new CountDownLatch(1);
		try (var pool = Executors.newFixedThreadPool(attempts)) {
			for (int i = 0; i < attempts; i++) {
				pool.submit(() -> {
					start.await();
					var exc = new Exchange(null);
					try {
						strategy.dispatch(lb, exc);
						admittedExchanges.add(exc);
						admitted.incrementAndGet();
					} catch (RuntimeException busy) {
						// expected once the cap is reached
					}
					return null;
				});
			}
			start.countDown();
			pool.shutdown();
			assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS));
		}
		assertEquals(10, admitted.get());

		// releasing every admitted request concurrently makes the full capacity available again
		var releaseStart = new CountDownLatch(1);
		try (var pool = Executors.newFixedThreadPool(admittedExchanges.size())) {
			for (var exc : admittedExchanges) {
				pool.submit(() -> {
					releaseStart.await();
					strategy.done(exc);
					return null;
				});
			}
			releaseStart.countDown();
			pool.shutdown();
			assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS));
		}
		for (int i = 0; i < 10; i++)
			assertSame(node, strategy.dispatch(lb, new Exchange(null)));
	}

	/**
	 * A request of an existing session gets its node without dispatch().
	 */
	@Test
	void requestOfExistingSessionReleasesNothing() throws Exception {
		final var strategy = strategy(1);
		final var balancer = balancer(strategy, new Node("localhost", 2000));
		balancer.setSessionIdExtractor((exc, flow) -> "session1");
		assertEquals(CONTINUE, balancer.handleRequest(exchange()));

		final var sameSession = exchange();
		assertEquals(CONTINUE, balancer.handleRequest(sameSession));
		balancer.handleAbort(sameSession);

		assertBusy(strategy, balancer);
	}

	@Test
	void failedSessionIdExtractionFromResponseReleasesSlot() throws Exception {
		final var node = new Node("localhost", 2000);
		final var strategy = strategy(1);
		final var balancer = balancer(strategy, node);
		balancer.setSessionIdExtractor((exc, flow) -> {
			if (flow.isResponse())
				throw new IllegalStateException("broken response");
			return null;
		});
		balancer.init(new DummyTestRouter());
		final var exc = exchange();
		assertEquals(CONTINUE, balancer.handleRequest(exc));

		assertEquals(ABORT, balancer.handleResponse(exc));

		assertSame(node, strategy.dispatch(balancer, new Exchange(null)));
	}

	/**
	 * E.g. a script that returns RETURN without setting a response. The balancer fails then while it collects the
	 * statistics, and its handleAbort() is not called.
	 */
	@Test
	void missingResponseReleasesSlot() throws Exception {
		final var node = new Node("localhost", 2000);
		final var strategy = strategy(1);
		final var balancer = balancer(strategy, node);
		final var router = new DummyTestRouter();
		balancer.init(router);
		final var returnWithoutResponse = new AbstractInterceptor() {
			@Override
			public Outcome handleRequest(Exchange exc) {
				return RETURN;
			}
		};

		assertEquals(ABORT, new FlowController(router).invokeRequestHandlers(exchange(), List.of(balancer, returnWithoutResponse)));

		assertSame(node, strategy.dispatch(balancer, new Exchange(null)));
	}

	@Test
	void sameExchangeDispatchedTwiceReleasesBothSlots() throws Exception {
		final var node1 = new Node("node1", 2000);
		final var node2 = new Node("node2", 2000);
		final var strategy = strategy(1);
		final var balancer = balancer(strategy, node1, node2);
		final var exc = new Exchange(null);
		assertSame(node1, strategy.dispatch(balancer, exc));
		assertSame(node2, strategy.dispatch(balancer, exc));

		strategy.done(exc);
		assertSame(node2, strategy.dispatch(balancer, new Exchange(null)));

		strategy.done(exc);
		assertSame(node1, strategy.dispatch(balancer, new Exchange(null)));

		strategy.done(exc);
		assertBusy(strategy, balancer);
	}

	@Test
	void noNodeAvailable() {
		final var strategy = strategy(1);
		assertThrows(EmptyNodeListException.class, () -> strategy.dispatch(balancer(strategy), new Exchange(null)));
	}

	@Test
	void interruptEndsWaiting() throws Exception {
		final var strategy = strategy(1);
		strategy.setRetryTimeOnBusy(60_000);
		final var balancer = balancer(strategy, new Node("localhost", 2000));
		strategy.dispatch(balancer, new Exchange(null));

		Thread.currentThread().interrupt();
		try {
			final var e = assertThrows(RuntimeException.class, () -> strategy.dispatch(balancer, new Exchange(null)));
			assertSame(InterruptedException.class, e.getCause().getClass());
		} finally {
			assertTrue(Thread.interrupted(), "interrupt flag is kept"); // also clears it for the next test
		}
	}

	private static void assertBusy(ByThreadStrategy strategy, LoadBalancingInterceptor balancer) {
		final var e = assertThrows(RuntimeException.class, () -> strategy.dispatch(balancer, new Exchange(null)));
		assertEquals("All available servers are busy.", e.getMessage());
	}

	private static ByThreadStrategy strategy(int maxNumberOfThreadsPerEndpoint) {
		final var strategy = new ByThreadStrategy();
		strategy.setMaxNumberOfThreadsPerEndpoint(maxNumberOfThreadsPerEndpoint);
		strategy.setRetryTimeOnBusy(1);
		return strategy;
	}

	private static LoadBalancingInterceptor balancer(ByThreadStrategy strategy, Node... nodes) {
		final var cluster = new Cluster();
		cluster.setNodes(List.of(nodes));
		final var balancer = new LoadBalancingInterceptor();
		balancer.setClusters(List.of(cluster));
		balancer.setDispatchingStrategy(strategy);
		return balancer;
	}

	private static Exchange exchange() throws Exception {
		return get("/").buildExchange();
	}
}
