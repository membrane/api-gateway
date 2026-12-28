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
import com.predic8.membrane.core.router.DummyTestRouter;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;

import static com.predic8.membrane.core.http.Request.get;
import static com.predic8.membrane.core.interceptor.Outcome.ABORT;
import static com.predic8.membrane.core.interceptor.Outcome.CONTINUE;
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
		first.setProperty("dispatchedNode", node);
		first.setOriginalRequestUri("http://localhost:2000/");
		strategy.done(first);

		// the slot must be free again
		assertSame(node, strategy.dispatch(lb, new Exchange(null)));
	}

	@Test
	void abortReleasesSlot() throws Exception {
		final var node = new Node("localhost", 2000);
		final var strategy = strategy(1);
		final var balancer = balancer(strategy, node);
		final var exc = new Exchange(null);
		strategy.dispatch(balancer, exc);

		balancer.handleAbort(exc);

		assertSame(node, strategy.dispatch(balancer, new Exchange(null)));
	}

	@Test
	void abortOfExchangeWithoutSlotReleasesNothing() throws Exception {
		final var node = new Node("localhost", 2000);
		final var strategy = strategy(1);
		final var balancer = balancer(strategy, node);
		strategy.dispatch(balancer, new Exchange(null));

		balancer.handleAbort(new Exchange(null));

		assertBusy(strategy, balancer);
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
	void twoStrategiesReleaseTheirOwnSlot() throws Exception {
		final var node = new Node("localhost", 2000);
		final var strategy1 = strategy(1);
		final var strategy2 = strategy(1);
		final var balancer1 = balancer(strategy1, node);
		final var balancer2 = balancer(strategy2, node);
		final var exc = new Exchange(null);
		strategy1.dispatch(balancer1, exc);
		strategy2.dispatch(balancer2, exc);

		strategy2.done(exc);

		assertSame(node, strategy2.dispatch(balancer2, new Exchange(null)));
		assertBusy(strategy1, balancer1);
	}

	@Test
	void concurrentRequestsStayBelowTheLimitAndReleaseEverySlot() throws Exception {
		final var strategy = strategy(10);
		final var balancer = balancer(strategy, new Node("localhost", 2000));

		for (int round = 0; round < 20; round++) {
			final var exchanges = IntStream.range(0, 50).mapToObj(i -> new Exchange(null)).toList();

			final var dispatched = runConcurrently(exchanges.stream().<Callable<Boolean>>map(exc -> () -> {
				try {
					strategy.dispatch(balancer, exc);
					return true;
				} catch (RuntimeException busy) {
					return false;
				}
			}).toList());
			assertEquals(10, dispatched.stream().filter(d -> d).count());

			runConcurrently(exchanges.stream().<Callable<Boolean>>map(exc -> () -> {
				strategy.done(exc);
				return true;
			}).toList());
		}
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

	private static List<Boolean> runConcurrently(List<Callable<Boolean>> tasks) throws Exception {
		try (final var executor = Executors.newFixedThreadPool(tasks.size())) {
			return executor.invokeAll(tasks).stream().map(Future::resultNow).toList();
		}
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
