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

package com.predic8.membrane.core.exchangestore;

import com.predic8.membrane.core.exchange.*;
import com.predic8.membrane.core.http.*;
import com.predic8.membrane.core.interceptor.Interceptor.*;
import com.predic8.membrane.core.interceptor.rest.*;
import org.junit.jupiter.api.*;

import java.time.*;
import java.util.*;
import java.util.regex.*;

import static com.predic8.membrane.core.http.Response.ok;
import static java.time.Duration.ofSeconds;
import static org.junit.jupiter.api.Assertions.*;

public class LimitedMemoryExchangeStoreTest {

	private static LimitedMemoryExchangeStore store;

	@BeforeAll
	public static void setUp() throws Exception {
		store = new LimitedMemoryExchangeStore();
	}

	@Test
	public void testStore() throws Exception {

		store.setMaxSize(500000);

		store.snap(getExchange("0"), Flow.RESPONSE);
		Exchange exc = getExchange("1");
		store.snap(exc, Flow.RESPONSE);

		assertEquals(2, store.getAllExchangesAsList().size());
		assertStore(0, "0");
		assertStore(1, "1");

		store.setMaxSize(store.getCurrentSize() + 1);

		store.snap(getExchange("2"), Flow.RESPONSE);

		assertEquals(2, store.getAllExchangesAsList().size());
		assertStore(0, "1");
		assertStore(1, "2");

	}

	@Test
	void waitForModificationEndsAfterTimeLimitWithoutModification() {
		final var store = new LimitedMemoryExchangeStore();
		assertTimeoutPreemptively(ofSeconds(10), () -> store.waitForModification(store.getLastModified(), 100));
	}

	/**
	 * The store listed a new call before its request was attached. A search of the admin console running at that
	 * moment failed, and the console stopped refreshing.
	 */
	@Test
	void callIsListedOnlyWithItsRequest() throws Exception {
		final var freshStore = new LimitedMemoryExchangeStore();
		final var failures = new ArrayList<Exception>();
		final var request = new Request() {
			@Override
			public <T extends Message> T createSnapshot(Runnable bodyUpdatedCallback, BodyCollectingMessageObserver.Strategy strategy, long limit) {
				try {
					freshStore.getFilteredSortedPaged(new QueryParameter(Map.of("search", ""), Pattern.compile("").matcher("")), false);
				} catch (Exception e) {
					failures.add(e);
				}
				return super.createSnapshot(bodyUpdatedCallback, strategy, limit);
			}
		};
		request.setMethod("GET");
		request.setUri("/test");
		final var exc = new Exchange(null);
		exc.setRequest(request);

		freshStore.snap(exc, Flow.REQUEST);

		assertEquals(List.of(), failures);
		assertEquals("/test", freshStore.getAllExchangesAsList().getFirst().getRequest().getUri());
	}

	/**
	 * An empty request body reports the snapshot complete at once, before the call is listed. A waiting reader woken
	 * then sees the store without the call, so listing it must signal a newer change, even in the same millisecond.
	 */
	@Test
	void listingRequestIsNewerThanItsEarlyBodySignal() {
		final var freshStore = new LimitedMemoryExchangeStore();
		final var signalled = new ArrayList<Long>();
		final var request = new Request() {
			@Override
			public <T extends Message> T createSnapshot(Runnable bodyUpdatedCallback, BodyCollectingMessageObserver.Strategy strategy, long limit) {
				return super.createSnapshot(recordModification(freshStore, bodyUpdatedCallback, signalled), strategy, limit);
			}
		};
		request.setMethod("GET");
		request.setUri("/test");
		final var exc = new Exchange(null);
		exc.setRequest(request);

		freshStore.snap(exc, Flow.REQUEST);

		assertEquals(1, signalled.size());
		assertTrue(freshStore.getLastModified() > signalled.getFirst());
	}

	/**
	 * Like {@link #listingRequestIsNewerThanItsEarlyBodySignal()}, for the move of a call from in flight to completed.
	 */
	@Test
	void completingCallIsNewerThanItsEarlyBodySignal() throws Exception {
		final var freshStore = new LimitedMemoryExchangeStore();
		final var signalled = new ArrayList<Long>();
		final var exc = Request.get("/test").buildExchange();
		freshStore.snap(exc, Flow.REQUEST);
		final var response = new Response() {
			@Override
			public <T extends Message> T createSnapshot(Runnable bodyUpdatedCallback, BodyCollectingMessageObserver.Strategy strategy, long limit) {
				return super.createSnapshot(recordModification(freshStore, bodyUpdatedCallback, signalled), strategy, limit);
			}
		};
		response.setStatusCode(200);
		exc.setResponse(response);

		freshStore.snap(exc, Flow.RESPONSE);

		assertEquals(1, signalled.size());
		assertTrue(freshStore.getLastModified() > signalled.getFirst());
	}

	/**
	 * Under load the modification token can run ahead of wall time. After a restart the browser still sends the
	 * old store's token, which may be greater than the new store's.
	 */
	@Test
	void tokenOfAnotherStoreDoesNotWait() {
		final var freshStore = new LimitedMemoryExchangeStore();
		assertTimeoutPreemptively(Duration.ofSeconds(2), () -> freshStore.waitForModification(freshStore.getLastModified() + 1_000));
	}

	@Test
	void currentTokenWaitsForTheNextModification() throws Exception {
		final var freshStore = new LimitedMemoryExchangeStore();
		final var waiter = new Thread(() -> {
			try {
				freshStore.waitForModification(freshStore.getLastModified());
			} catch (InterruptedException ignored) {
			}
		});
		waiter.start();
		waiter.join(300);
		assertTrue(waiter.isAlive());

		freshStore.snap(Request.get("/test").buildExchange(), Flow.REQUEST);

		waiter.join(2_000);
		assertFalse(waiter.isAlive());
	}

	private static Runnable recordModification(LimitedMemoryExchangeStore store, Runnable bodyUpdatedCallback, List<Long> signalled) {
		return () -> {
			bodyUpdatedCallback.run();
			signalled.add(store.getLastModified());
		};
	}

	private void assertStore(int pos, String value) {
		assertEquals(value, store.getAllExchangesAsList().get(pos).getProperty("id"));
	}

	private Exchange getExchange(String id) throws Exception {
		var exc = Request.get("/test").buildExchange();
		exc.setProperty("id", id);
		exc.setResponse(ok().body("<xml />").build());
		return exc;
	}
}
