/* Copyright 2009, 2012 predic8 GmbH, www.predic8.com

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
import com.predic8.membrane.annot.MCElement;
import com.predic8.membrane.core.exchange.AbstractExchange;
import com.predic8.membrane.core.router.Router;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;

/**
 * @description Dispatches each request to a node that has fewer than maxNumberOfThreadsPerEndpoint requests in flight,
 * capping concurrency per node. When every node is at capacity it waits retryTimeOnBusy milliseconds and tries again.
 * After five attempts it fails the request with an error.
 * @yaml <pre><code>
 * balancer:
 *   byThreadStrategy:
 *     maxNumberOfThreadsPerEndpoint: 10
 *   clusters:
 *     - nodes:
 *         - host: node1.predic8.com
 *           port: 8080
 * </code></pre>
 */
@MCElement(name="byThreadStrategy")
public class ByThreadStrategy implements DispatchingStrategy {

	private static final int MAX_ATTEMPTS = 5;

	private int maxNumberOfThreadsPerEndpoint = 5;
	private int retryTimeOnBusy = 1000;

	/** Free slots per node, by host:port. */
	private final Map<String, Semaphore> slots = new ConcurrentHashMap<>();

	/**
	 * Exchange property with the slots the exchange holds in this strategy. Unique per instance, because an
	 * exchange can pass several balancers.
	 */
	private final String heldSlotsProperty = "membrane.balancer.bythread.heldslots." + UUID.randomUUID();

	@Override
	public Node dispatch(LoadBalancingInterceptor interceptor, AbstractExchange exc) throws EmptyNodeListException {
		for (int attempt = 1; ; attempt++) {
			final var nodes = interceptor.getEndpoints();
			if (nodes.isEmpty())
				throw new EmptyNodeListException();

			for (final var node : nodes) {
				final var slot = slotsOf(node);
				if (slot.tryAcquire()) {
					heldSlots(exc).push(slot);
					return node;
				}
			}

			if (attempt == MAX_ATTEMPTS)
				throw new RuntimeException("All available servers are busy.");
			waitForFreeSlot();
		}
	}

	/**
	 * Releases the slot taken last. Does nothing if the exchange holds none, e.g. because its node came from a
	 * session or its slot is already released.
	 */
	@Override
	public void done(AbstractExchange exc) {
		final var slot = heldSlots(exc).poll();
		if (slot != null)
			slot.release();
	}

	private Semaphore slotsOf(Node node) {
		return slots.computeIfAbsent(node.getHost() + ":" + node.getPort(),
				key -> new Semaphore(maxNumberOfThreadsPerEndpoint));
	}

	/**
	 * A stack, because internal routing can send an exchange through the same balancer again before the first
	 * pass is done. The response flow runs in reverse, so the slot taken last is released first.
	 */
	@SuppressWarnings("unchecked")
	private Deque<Semaphore> heldSlots(AbstractExchange exc) {
		Deque<Semaphore> held = exc.getProperty(heldSlotsProperty, Deque.class);
		if (held == null) {
			held = new ArrayDeque<>();
			exc.setProperty(heldSlotsProperty, held);
		}
		return held;
	}

	private void waitForFreeSlot() {
		try {
			Thread.sleep(retryTimeOnBusy);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new RuntimeException("Interrupted while waiting for a free server.", e);
		}
	}

	/**
	 * @description Maximum number of requests allowed in flight per node at the same time.
	 * @default 5
	 */
	@MCAttribute
	public void setMaxNumberOfThreadsPerEndpoint(int maxNumberOfThreadsPerEndpoint) {
		this.maxNumberOfThreadsPerEndpoint = maxNumberOfThreadsPerEndpoint;
	}

	/**
	 * @description Time in milliseconds to wait before retrying when all nodes are at capacity.
	 * @default 1000
	 */
	@MCAttribute
	public void setRetryTimeOnBusy(int retryTimeOnBusy) {
		this.retryTimeOnBusy = retryTimeOnBusy;
	}

	public int getMaxNumberOfThreadsPerEndpoint() {
		return maxNumberOfThreadsPerEndpoint;
	}

	public int getRetryTimeOnBusy() {
		return retryTimeOnBusy;
	}

	@Override
	public void init(Router router) {
		// do nothing
	}
}
