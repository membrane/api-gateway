/* Copyright 2015 predic8 GmbH, www.predic8.com

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

   http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License. */

package com.predic8.membrane.core.interceptor.ratelimit;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.http.Header;
import com.predic8.membrane.core.http.ReadingBodyException;
import com.predic8.membrane.core.http.Request;
import com.predic8.membrane.core.http.Response;
import com.predic8.membrane.core.interceptor.AbstractInterceptor;
import com.predic8.membrane.core.interceptor.Interceptor;
import com.predic8.membrane.core.interceptor.Outcome;
import com.predic8.membrane.core.router.DummyTestRouter;
import com.predic8.membrane.core.util.URIFactory;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.core.LogEvent;
import org.jetbrains.annotations.NotNull;
import org.jose4j.jwt.JwtClaims;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URISyntaxException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static com.predic8.membrane.core.http.Header.*;
import static com.predic8.membrane.core.http.MimeType.APPLICATION_JSON;
import static com.predic8.membrane.core.http.Request.post;
import static com.predic8.membrane.core.interceptor.Outcome.CONTINUE;
import static com.predic8.membrane.core.interceptor.Outcome.RETURN;
import static com.predic8.membrane.core.interceptor.ratelimit.RateLimitInterceptor.*;
import static com.predic8.membrane.core.lang.ExchangeExpression.Language.JSONPATH;
import static com.predic8.membrane.test.TestAppender.captureLog;
import static java.lang.Long.parseLong;
import static java.lang.Thread.sleep;
import static java.time.Duration.ofHours;
import static java.time.Duration.ofMinutes;
import static java.time.Duration.ofSeconds;
import static java.util.stream.IntStream.range;
import static org.junit.jupiter.api.Assertions.*;

public class RateLimitInterceptorTest {

	private static final Logger log = LoggerFactory.getLogger(RateLimitInterceptorTest.class.getName());

	private final static ObjectMapper om = new ObjectMapper();

	@Test
	void setLimitDuration() {
		RateLimitInterceptor interceptor = new RateLimitInterceptor() {{
			setRequestLimitDuration("PT10S");
		}};
		assertEquals("PT10S",interceptor.getRequestLimitDuration());

		interceptor.setRequestLimitDuration("PT10M");
		assertEquals("PT10M",interceptor.getRequestLimitDuration());
	}

	@ParameterizedTest
	@ValueSource( strings = {"properties.a","path","json.foo","method","path + method","headers.host","exchange.remoteAddrIp"})
	void simplePropertyExpression(String expression) throws Exception {

		log.info("expression: {}", expression);

		Exchange exc1 = prepareRequest("aaa");
		Exchange exc2 = prepareRequest("bbb");

		RateLimitInterceptor interceptor = new RateLimitInterceptor(ofSeconds(10),3);
		interceptor.setKeyExpression(expression);
		interceptor.init(new DummyTestRouter());

		assertEquals(CONTINUE, interceptor.handleRequest(exc1));
		assertEquals(CONTINUE, interceptor.handleRequest(exc2));
		assertEquals(CONTINUE, interceptor.handleRequest(exc1));
		assertEquals(CONTINUE, interceptor.handleRequest(exc2));
		assertEquals(CONTINUE, interceptor.handleRequest(exc1));
		assertEquals(CONTINUE, interceptor.handleRequest(exc2));
		assertEquals(RETURN, interceptor.handleRequest(exc1));
		assertEquals(RETURN, interceptor.handleRequest(exc2));


		Header h1 = exc1.getResponse().getHeader();
		assertEquals("PT10S", h1.getFirstValue(X_RATELIMIT_DURATION));
		assertEquals("3", h1.getFirstValue(X_RATELIMIT_LIMIT));

		assertTrue(parseLong(h1.getFirstValue(X_RATELIMIT_RESET)) > 0);
	}

	@Test
	void resetTimeUsesKeyExpression() throws Exception {
		var interceptor = new RateLimitInterceptor(ofMinutes(1), 1);
		interceptor.setKeyExpression("headers['X-Api-Key']");
		interceptor.init(new DummyTestRouter());

		// LazyRateLimit currently shares one reset time across all keys, masking issue #3387.
		// Keep its real request counting, but distinguish the API-key and remote-IP reset times.
		final var keyDeadline = LocalDateTime.now().plusSeconds(42);
		var strategy = new LazyRateLimit(ofMinutes(1), 1) {
			@Override
			public RequestCount countRequest(String key) {
				return new RequestCount(super.countRequest(key).count(), "key:customer-a".equals(key) ? keyDeadline : LocalDateTime.now());
			}
		};
		var strategyField = RateLimitInterceptor.class.getDeclaredField("strategy");
		strategyField.setAccessible(true);
		strategyField.set(interceptor, strategy);

		var exc = new Request.Builder()
				.header("X-Api-Key", "customer-a")
				.buildExchange();
		exc.setRemoteAddrIp("192.0.2.1");

		assertEquals(CONTINUE, interceptor.handleRequest(exc));
		assertEquals(RETURN, interceptor.handleRequest(exc));
		assertEquals(429, exc.getResponse().getStatusCode());

		var detail = om.readTree(exc.getResponse().getBodyAsStringDecoded()).get("detail").asText();
		final var reset = exc.getResponse().getHeader().getFirstValue(X_RATELIMIT_RESET);
		assertAll(
				// 41 if a second has begun since the deadline was set
				() -> assertTrue(List.of("41", "42").contains(reset), reset),
				() -> assertEquals("The quota of the rate limit is exceeded. Try again in %s seconds.".formatted(reset), detail)
		);
	}

	@Test
	void keyExpressionEvaluatingToNullFallsBackToClientIp() throws Exception {
		final var interceptor = new RateLimitInterceptor(ofMinutes(1), 1);
		interceptor.setLanguage(JSONPATH);
		interceptor.setKeyExpression("$.missing");
		interceptor.init(new DummyTestRouter());

		// JSONPath returns null for a path that does not exist
		final var excA = createJsonExchange("a");
		excA.setRemoteAddrIp("192.0.2.1");
		final var excB = createJsonExchange("a");
		excB.setRemoteAddrIp("192.0.2.2");

		assertMissingKeysCountedPerClientIp(interceptor, excA, excB);
	}

	@Test
	void failingKeyExpressionFallsBackToClientIp() throws Exception {
		final var interceptor = new RateLimitInterceptor(ofMinutes(1), 1);
		interceptor.setKeyExpression("headers['X-Api-Key'].substring(10)");
		interceptor.init(new DummyTestRouter());

		// substring(10) of a short value throws during evaluation
		final var excA = new Request.Builder().header("X-Api-Key", "short").buildExchange();
		excA.setRemoteAddrIp("192.0.2.1");
		final var excB = new Request.Builder().header("X-Api-Key", "short").buildExchange();
		excB.setRemoteAddrIp("192.0.2.2");

		assertMissingKeysCountedPerClientIp(interceptor, excA, excB);
	}

	private static void assertMissingKeysCountedPerClientIp(RateLimitInterceptor interceptor, Exchange excA, Exchange excB) {
		assertEquals(CONTINUE, interceptor.handleRequest(excA));
		assertEquals(CONTINUE, interceptor.handleRequest(excB));
		assertEquals(RETURN, interceptor.handleRequest(excA));
		assertEquals(429, excA.getResponse().getStatusCode());
	}

	@Test
	void keyValueCannotTakeOverClientIpFallbackBucket() throws Exception {
		final var interceptor = new RateLimitInterceptor(ofMinutes(1), 1);
		interceptor.setKeyExpression("headers['X-Api-Key']");
		interceptor.init(new DummyTestRouter());

		final var withoutKey = new Request.Builder().buildExchange();
		withoutKey.setRemoteAddrIp("192.0.2.1");
		final var spoofingKey = new Request.Builder().header("X-Api-Key", "192.0.2.1").buildExchange();
		spoofingKey.setRemoteAddrIp("192.0.2.2");

		assertEquals(CONTINUE, interceptor.handleRequest(spoofingKey));
		assertEquals(CONTINUE, interceptor.handleRequest(withoutKey));
	}

	@Test
	void keyIsDeterminedOncePerRejectedRequest() throws Exception {
		final var calls = new AtomicInteger();
		final var interceptor = new RateLimitInterceptor(ofMinutes(1), 1) {
			@Override
			protected String getClientIp(Exchange exc) {
				calls.incrementAndGet();
				return super.getClientIp(exc);
			}
		};
		interceptor.init(new DummyTestRouter());

		final var exc = new Request.Builder().buildExchange();
		exc.setRemoteAddrIp("192.0.2.1");

		assertEquals(CONTINUE, interceptor.handleRequest(exc));
		calls.set(0);
		assertEquals(RETURN, interceptor.handleRequest(exc));
		assertEquals(1, calls.get());
	}

	@Test
	void successfulResponseCarriesRemainingQuota() {
		final var router = new DummyTestRouter();
		final var limiter = limiter(router, 3);

		final var first = sendThroughFlow(router, limiter, backend());
		final var second = sendThroughFlow(router, limiter, backend());

		final var h = second.getResponse().getHeader();
		assertAll(
				() -> assertEquals("2", first.getResponse().getHeader().getFirstValue(X_RATELIMIT_REMAINING)),
				() -> assertEquals("1", h.getFirstValue(X_RATELIMIT_REMAINING)),
				() -> assertEquals("3", h.getFirstValue(X_RATELIMIT_LIMIT)),
				() -> assertEquals("PT1M", h.getFirstValue(X_RATELIMIT_DURATION)),
				() -> assertTrue(parseLong(h.getFirstValue(X_RATELIMIT_RESET)) > 0),
				() -> assertNull(h.getFirstValue(RETRY_AFTER))
		);
	}

	@Test
	void resetTimeIsCountedDownWhileTheBackendIsCalled() throws Exception {
		final var router = new DummyTestRouter();
		final var limiter = limiter(router, 3);
		final var deadline = LocalDateTime.now().plusSeconds(10);
		final var strategyField = RateLimitInterceptor.class.getDeclaredField("strategy");
		strategyField.setAccessible(true);
		strategyField.set(limiter, new LazyRateLimit(ofMinutes(1), 3) {
			@Override
			public RequestCount countRequest(String key) {
				return new RequestCount(super.countRequest(key).count(), deadline);
			}
		});
		final var slowBackend = new AbstractInterceptor() {
			@Override
			public Outcome handleRequest(Exchange exc) {
				try {
					sleep(2000);
				} catch (InterruptedException e) {
					throw new RuntimeException(e);
				}
				exc.setResponse(Response.ok().build());
				return RETURN;
			}
		};

		final var exc = sendThroughFlow(router, limiter, slowBackend);

		assertTrue(parseLong(exc.getResponse().getHeader().getFirstValue(X_RATELIMIT_RESET)) <= 8);
	}

	@Test
	void resetTimeIsTakenFromThePeriodTheRequestWasCountedIn() throws Exception {
		final var limiter = new RateLimitInterceptor(ofMinutes(1), 1);
		limiter.init(new DummyTestRouter());
		final var strategyField = RateLimitInterceptor.class.getDeclaredField("strategy");
		strategyField.setAccessible(true);
		strategyField.set(limiter, new LazyRateLimit(ofMinutes(1), 1) {
			@Override
			public RequestCount countRequest(String key) {
				final var requestCount = super.countRequest(key);
				// Another thread starts a new, longer period right after the rejected request was counted
				if (requestCount.count() > 1)
					setRequestLimitDuration(ofHours(1));
				return requestCount;
			}
		});

		final var exc = new Request.Builder().buildExchange();
		exc.setRemoteAddrIp("192.0.2.1");
		limiter.handleRequest(exc);
		limiter.handleRequest(exc);

		assertEquals(429, exc.getResponse().getStatusCode());
		assertTrue(parseLong(exc.getResponse().getHeader().getFirstValue(RETRY_AFTER)) <= 60);
	}

	@Test
	void quotaHeadersReplaceThoseOfTheBackend() {
		final var router = new DummyTestRouter();
		final var backend = new AbstractInterceptor() {
			@Override
			public Outcome handleRequest(Exchange exc) {
				exc.setResponse(Response.ok().header(X_RATELIMIT_LIMIT, "1000").build());
				return RETURN;
			}
		};

		final var exc = sendThroughFlow(router, limiter(router, 3), backend);

		assertEquals("3", exc.getResponse().getHeader().getValuesAsString(X_RATELIMIT_LIMIT));
	}

	@Test
	void rejectionShowsNoRemainingRequests() {
		final var interceptor = new RateLimitInterceptor(ofMinutes(1), 1);
		interceptor.init(new DummyTestRouter());

		final var exc = new Request.Builder().buildExchange();
		exc.setRemoteAddrIp("192.0.2.1");
		assertEquals(CONTINUE, interceptor.handleRequest(exc));
		assertEquals(RETURN, interceptor.handleRequest(exc));

		assertEquals("0", exc.getResponse().getHeader().getFirstValue(X_RATELIMIT_REMAINING));
	}

	@Test
	void limiterWithFewestRemainingRequestsIsReported() {
		final var router = new DummyTestRouter();
		final var global = limiter(router, 10);
		final var api = limiter(router, 2);

		final var exc = sendThroughFlow(router, global, api, backend());

		final var h = exc.getResponse().getHeader();
		assertEquals("2", h.getFirstValue(X_RATELIMIT_LIMIT));
		assertEquals("1", h.getFirstValue(X_RATELIMIT_REMAINING));
	}

	@Test
	void rejectingLimiterIsReportedThroughEarlierLimiters() {
		final var router = new DummyTestRouter();
		final var global = limiter(router, 2);
		final var api = limiter(router, 1);

		sendThroughFlow(router, global, api, backend());
		// Both limiters have no requests left now, but only the API limiter rejects
		final var exc = sendThroughFlow(router, global, api, backend());

		final var h = exc.getResponse().getHeader();
		assertAll(
				() -> assertEquals(429, exc.getResponse().getStatusCode()),
				() -> assertEquals("1", h.getFirstValue(X_RATELIMIT_LIMIT)),
				() -> assertEquals("0", h.getFirstValue(X_RATELIMIT_REMAINING)),
				() -> assertNotNull(h.getFirstValue(RETRY_AFTER))
		);
	}

	private static RateLimitInterceptor limiter(DummyTestRouter router, int requestLimit) {
		final var limiter = new RateLimitInterceptor(ofMinutes(1), requestLimit);
		limiter.init(router);
		return limiter;
	}

	private static Interceptor backend() {
		return new AbstractInterceptor() {
			@Override
			public Outcome handleRequest(Exchange exc) {
				exc.setResponse(Response.ok().build());
				return RETURN;
			}
		};
	}

	/**
	 * Runs the request and response flow like the gateway does, so a limiter only sees the response if it
	 * declares the response flow.
	 */
	private static Exchange sendThroughFlow(DummyTestRouter router, Interceptor... interceptors) {
		final var exc = new Request.Builder().buildExchange();
		exc.setRemoteAddrIp("192.0.2.1");
		router.getFlowController().invokeRequestHandlers(exc, List.of(interceptors));
		return exc;
	}

	@Test
	void productionShowsRetryTimeAndLimits() throws Exception {
		final var interceptor = new RateLimitInterceptor(ofMinutes(1), 1);
		interceptor.init(DummyTestRouter.productionRouter());

		final var exc = new Request.Builder().buildExchange();
		exc.setRemoteAddrIp("192.0.2.1");

		assertEquals(CONTINUE, interceptor.handleRequest(exc));
		assertEquals(RETURN, interceptor.handleRequest(exc));
		assertEquals(429, exc.getResponse().getStatusCode());

		final var reset = exc.getResponse().getHeader().getFirstValue(X_RATELIMIT_RESET);
		final var json = om.readTree(exc.getResponse().getBodyAsStringDecoded());
		assertAll(
				() -> assertEquals(reset, exc.getResponse().getHeader().getFirstValue(RETRY_AFTER)),
				() -> assertEquals("The quota of the rate limit is exceeded. Try again in %s seconds.".formatted(reset), json.get("detail").asText()),
				() -> assertEquals(1, json.get("limit").asInt()),
				() -> assertEquals("PT1M", json.get("duration").asText())
		);
	}

	@Test
	void keyExpressionOnMalformedBodyIs400() throws Exception {
		var interceptor = new RateLimitInterceptor(ofMinutes(1), 1);
		interceptor.setLanguage(JSONPATH);
		interceptor.setKeyExpression("$.application");
		interceptor.init(new DummyTestRouter());

		var exc = post("/foo").contentType(APPLICATION_JSON).body("{\"application\":").buildExchange();

		assertEquals(RETURN, interceptor.handleRequest(exc));
		assertEquals(400, exc.getResponse().getStatusCode());
	}

	@Test
	void keyExpressionOnUndecodableBodyIsLeftToFlowController() throws Exception {
		var interceptor = new RateLimitInterceptor(ofMinutes(1), 1);
		interceptor.setLanguage(JSONPATH);
		interceptor.setKeyExpression("$.application");
		interceptor.init(new DummyTestRouter());

		var exc = post("/foo").contentType(APPLICATION_JSON).body("{\"application\":\"a\"}").buildExchange();
		// Not gzip-compressed. The header is set after the body, which would remove it
		exc.getRequest().getHeader().setValue(CONTENT_ENCODING, "gzip");

		// FlowController answers it with 400 body-decoding
		assertThrows(ReadingBodyException.class, () -> interceptor.handleRequest(exc));
	}

	@Test
	void jsonpathExpression() throws URISyntaxException {
		Exchange excA = createJsonExchange("a");
		Exchange excB = createJsonExchange("b");

		RateLimitInterceptor interceptor = new RateLimitInterceptor(ofSeconds(10),3);
		interceptor.setLanguage(JSONPATH);
		interceptor.setKeyExpression("$.application");
		interceptor.init(new DummyTestRouter());

		assertEquals(CONTINUE, interceptor.handleRequest(excA));
		assertEquals(CONTINUE, interceptor.handleRequest(excB));
		assertEquals(CONTINUE, interceptor.handleRequest(excA));
		assertEquals(CONTINUE, interceptor.handleRequest(excB));
		assertEquals(CONTINUE, interceptor.handleRequest(excA));
		assertEquals(CONTINUE, interceptor.handleRequest(excB));
		assertEquals(RETURN, interceptor.handleRequest(excA));
		assertEquals(RETURN, interceptor.handleRequest(excB));

		assertEquals(429, excA.getResponse().getStatusCode());
		assertEquals(429, excB.getResponse().getStatusCode());
	}

	private static Exchange createJsonExchange(String application) throws URISyntaxException {
        return post("/foo")
                .json("""
                        {
                             "application": "%s"
                        }
                        """.formatted(application))
                .contentType(APPLICATION_JSON)
                .buildExchange();
	}

	@NotNull
	private static Exchange prepareRequest(String value) throws URISyntaxException, JsonProcessingException {
		Exchange exc = new Request.Builder()
				.method(value)
				.url(new URIFactory(),"/" + value)
				.header("Host",value)
				.contentType(APPLICATION_JSON)
				.body(om.writeValueAsBytes(Map.of("foo",value)))
				.buildExchange();
		exc.setProperty("a",value);
		exc.setRemoteAddrIp(value);
		return exc;
	}

	@Test
	void testHandleRequestRateLimit1Second() throws Exception {
		Exchange exc = new Exchange(null);
		exc.setRequest(new Request.Builder().header("accept","html").build());
		exc.setResponse(Response.ResponseBuilder.newInstance().build());
		exc.setRemoteAddrIp("192.168.1.100");

		int tryLimit = 16;
		int rateLimitSeconds = 1;
		RateLimitInterceptor rli = new RateLimitInterceptor(ofSeconds(rateLimitSeconds), tryLimit);
		rli.init(new DummyTestRouter());

		for (int i = 0; i < tryLimit; i++) {
			assertEquals(CONTINUE, rli.handleRequest(exc));
		}

		assertEquals(RETURN, rli.handleRequest(exc));

		sleep(1000);
		for (int i = 0; i < tryLimit; i++) {
			assertEquals(CONTINUE, rli.handleRequest(exc));
		}

		assertEquals(RETURN, rli.handleRequest(exc));

	}

	@Test
	void rateLimitByJWT() {
		var interceptor = new RateLimitInterceptor(ofSeconds(10), 100);
		interceptor.setKeyExpression("properties.jwt.sub");
		interceptor.init(new DummyTestRouter());

		// done by JwtAuthInterceptor
		final var claims = new JwtClaims();
		claims.setSubject("fooman");

		assertJwtSubjectIsLimited(interceptor, claims);
	}

	@Test
	void rateLimitByJWTDifferentProperties() {
		var interceptor = new RateLimitInterceptor(ofSeconds(10), 100);
		interceptor.setKeyExpression("properties.jwt.sub");
		interceptor.init(new DummyTestRouter());

		// done by JwtAuthInterceptor
		final var claims = Map.of(
				"sub", "fooman"
		);

		assertJwtSubjectIsLimited(interceptor, claims);
	}

	/**
	 * Every request gets its own exchange, as in the gateway. The limiter writes to the exchange.
	 */
	private static void assertJwtSubjectIsLimited(RateLimitInterceptor interceptor, Object claims) {
		range(0, interceptor.getRequestLimit())
				.parallel()
				.forEach(i -> assertEquals(CONTINUE, interceptor.handleRequest(jwtExchange(claims))));

		assertEquals(RETURN, interceptor.handleRequest(jwtExchange(claims)));
	}

	private static Exchange jwtExchange(Object claims) {
		final var exc = new Request.Builder().buildExchange();
		exc.getProperties().put("jwt", claims);
		return exc;
	}

	@Test
	void handleRequestRateLimit1SecondConcurrency() throws Exception
	{
		int tryLimit = 16;
		int rateLimitSeconds = 1;
		final RateLimitInterceptor rli = new RateLimitInterceptor(ofSeconds(rateLimitSeconds), tryLimit);
		rli.init(new DummyTestRouter());
		
		ArrayList<Thread> threads = new ArrayList<>();
		final AtomicInteger continues = new AtomicInteger();
		final AtomicInteger returns = new AtomicInteger();
		for(int i = 0; i < 1000; i++)
		{
			Thread t = new Thread(() -> {
				try {
					Outcome out = rli.handleRequest(getExchange());
					if(out == CONTINUE)
					{
						continues.incrementAndGet();
					}
					else if(out == RETURN)
					{
						returns.incrementAndGet();
					}
				} catch (Exception e) {
					log.error("Error calling handleRequest: ",e);
				}
			});
			threads.add(t);
			t.start();
		}
		for(Thread t : threads)
		{
			t.join();
		}
		assertEquals(16, continues.get());
		assertEquals(984, returns.get());
	}

	@Test
	void getClientIpWithoutXForwardedFor() {
		Exchange exc = new Request.Builder().buildExchange();
		exc.setRemoteAddrIp("10.1.2.3");

		assertEquals("10.1.2.3", new RateLimitInterceptor().getClientIp(exc));
	}

	@Test
	void getClientIpTrustXForwardedFor() {
		RateLimitInterceptor interceptor;
		interceptor = new RateLimitInterceptor();
		interceptor.setTrustForwardedFor(true);

		Exchange exc = new Request.Builder().buildExchange();

		exc.getRequest().getHeader().add(X_FORWARDED_FOR, "171.1.1.2");

		assertEquals("171.1.1.2",interceptor.getClientIp(exc));
	}

	@Test
	void getClientIpTrustedProxyCountOfOne() {
		RateLimitInterceptor interceptor = new RateLimitInterceptor();
		interceptor.setTrustedProxyCount(1);
		interceptor.setTrustForwardedFor(true);

		Exchange exc = new Request.Builder().buildExchange();
		exc.getRequest().getHeader().add(X_FORWARDED_FOR, "171.1.1.2");
		exc.getRequest().getHeader().add(X_FORWARDED_FOR, "10.1.1.1");
		exc.setRemoteAddrIp("10.1.1.1");

		assertEquals("171.1.1.2",interceptor.getClientIp(exc));
	}

	@Test
	void getClientIpTrustedProxyCountOfTwo() {
		RateLimitInterceptor interceptor = new RateLimitInterceptor();
		interceptor.setTrustedProxyCount(2);
		interceptor.setTrustForwardedFor(true);

		Exchange exc = new Request.Builder().buildExchange();
		exc.getRequest().getHeader().add(X_FORWARDED_FOR, "192.1.1.2,	10.1.1.1, 172.0.0.1");
		exc.setRemoteAddrIp("172.0.0.1");

		assertEquals("192.1.1.2",interceptor.getClientIp(exc));
	}

	@Test
	void getClientIpTrustedProxyCountOfThree() {
		RateLimitInterceptor interceptor = new RateLimitInterceptor();
		interceptor.setTrustedProxyCount(3);
		interceptor.setTrustForwardedFor(true);

		Exchange exc = new Request.Builder().buildExchange();
		exc.getRequest().getHeader().add(X_FORWARDED_FOR, "192.1.1.2,	1.1.1.2,	10.1.1.1, 172.0.0.1");
		exc.setRemoteAddrIp("172.0.0.1");

		assertEquals("192.1.1.2",interceptor.getClientIp(exc));
	}

	/**
	 * One load balancer (10.0.0.2) in front of the gateway. The header is shown as the interceptor sees it, with the
	 * peer address appended by the gateway.
	 */
	@Test
	void getClientIpTrustedProxyCountOfOneUsesEntryOfTheLoadBalancer() {
		final var interceptor = new RateLimitInterceptor();
		interceptor.setTrustedProxyCount(1);
		interceptor.setTrustForwardedFor(true);

		final var exc = new Request.Builder().header(X_FORWARDED_FOR, "203.0.113.5, 10.0.0.2").buildExchange();
		exc.setRemoteAddrIp("10.0.0.2");

		assertEquals("203.0.113.5", interceptor.getClientIp(exc));
	}

	/**
	 * Entries left of the one the load balancer added are not evaluated.
	 */
	@Test
	void getClientIpTrustedProxyCountOfOneIgnoresEntriesBeforeTheLoadBalancer() {
		final var interceptor = new RateLimitInterceptor();
		interceptor.setTrustedProxyCount(1);
		interceptor.setTrustForwardedFor(true);

		final var exc = new Request.Builder().header(X_FORWARDED_FOR, "198.51.100.7, 203.0.113.5, 10.0.0.2").buildExchange();
		exc.setRemoteAddrIp("10.0.0.2");

		assertEquals("203.0.113.5", interceptor.getClientIp(exc));
	}

	@Test
	void getClientIpTrustedProxyCountOfZeroUsesThePeer() {
		final var interceptor = new RateLimitInterceptor();
		interceptor.setTrustedProxyCount(0);
		interceptor.setTrustForwardedFor(true);

		final var exc = new Request.Builder().header(X_FORWARDED_FOR, "203.0.113.5, 10.0.0.2").buildExchange();
		exc.setRemoteAddrIp("10.0.0.2");

		assertEquals("10.0.0.2", interceptor.getClientIp(exc));
	}


	@ParameterizedTest
	@ValueSource( strings = {"a","a,b","a,b,c"})
	void setTrustedProxyList(String v) {
		RateLimitInterceptor interceptor = new RateLimitInterceptor();
		interceptor.setTrustedProxyList(v);
		assertEquals(v,interceptor.getTrustedProxyList());
	}

	@Test
	void getClientIpTrustedProxyListOne() {
		RateLimitInterceptor interceptor = new RateLimitInterceptor();
		interceptor.setTrustedProxyList("10.0.0.1");
		interceptor.setTrustForwardedFor(true);

		Exchange exc = new Request.Builder().buildExchange();
		exc.getRequest().getHeader().add(X_FORWARDED_FOR, "	134.3.7.8,10.0.0.1");
		exc.setRemoteAddrIp("10.0.0.1");

		assertEquals("134.3.7.8",interceptor.getClientIp(exc));
	}
	@Test
	void getClientIpTrustedProxyListTwo() {
		RateLimitInterceptor interceptor = new RateLimitInterceptor();
		interceptor.setTrustedProxyList("10.0.0.1,172.0.0.1");
		interceptor.setTrustForwardedFor(true);

		Exchange exc = new Request.Builder().buildExchange();
		exc.getRequest().getHeader().add(X_FORWARDED_FOR, "	134.3.7.8,10.0.0.1,172.0.0.1");
		exc.setRemoteAddrIp("172.0.0.1");

		assertEquals("134.3.7.8",interceptor.getClientIp(exc));
	}

	/**
	 * A client that connects directly must not choose its address by sending the trusted proxies in X-Forwarded-For.
	 * The header is shown as the interceptor sees it, with the peer address appended by the gateway.
	 */
	@Test
	void getClientIpTrustedProxyListIgnoresHeaderOfUntrustedPeer() {
		final var interceptor = new RateLimitInterceptor();
		interceptor.setTrustedProxyList("10.0.0.1,172.0.0.1");
		interceptor.setTrustForwardedFor(true);

		final var exc = new Request.Builder().header(X_FORWARDED_FOR, "198.51.100.7, 10.0.0.1, 172.0.0.1, 203.0.113.9").buildExchange();
		exc.setRemoteAddrIp("203.0.113.9");

		assertEquals("203.0.113.9", interceptor.getClientIp(exc));
	}

	/**
	 * Entries left of the first untrusted address were written by the client and are ignored.
	 */
	@Test
	void getClientIpTrustedProxyListUsesFirstUntrustedEntryFromThePeer() {
		final var interceptor = new RateLimitInterceptor();
		interceptor.setTrustedProxyList("10.0.0.1");
		interceptor.setTrustForwardedFor(true);

		final var exc = new Request.Builder().header(X_FORWARDED_FOR, "198.51.100.7, 134.3.7.8, 10.0.0.1").buildExchange();
		exc.setRemoteAddrIp("10.0.0.1");

		assertEquals("134.3.7.8", interceptor.getClientIp(exc));
	}

	/**
	 * The socket reports IPv6 addresses in full form, the configuration may use the compressed one.
	 */
	@Test
	void getClientIpTrustedProxyListComparesAddressesByValue() {
		final var interceptor = new RateLimitInterceptor();
		interceptor.setTrustedProxyList("::1, 2001:db8::1");
		interceptor.setTrustForwardedFor(true);

		final var exc = new Request.Builder().header(X_FORWARDED_FOR, "134.3.7.8, 2001:0db8:0:0:0:0:0:1, 0:0:0:0:0:0:0:1").buildExchange();
		exc.setRemoteAddrIp("0:0:0:0:0:0:0:1");

		assertEquals("134.3.7.8", interceptor.getClientIp(exc));
	}

	@ParameterizedTest
	@ValueSource(strings = {"fe80::1%no-such-interface", "unknown", "198.51.100.7:4711"})
	void addressesThatAreNotCanonicalIpLiteralsAreKeptAsTheyAre(String address) {
		assertEquals(address, RateLimitInterceptor.normalizeAddress(" " + address + " "));
	}

	@Test
	void entriesThatAreNoIpAddressAreReported() {
		assertEquals(List.of("lb.internal", "198.51.100.7:4711"), RateLimitInterceptor.entriesThatAreNoIpAddress(List.of("10.0.0.2", "lb.internal", "::1", "198.51.100.7:4711")));
	}

	@Test
	void hostNameInTrustedProxyListDoesNotMatchThePeer() {
		final var interceptor = new RateLimitInterceptor();
		interceptor.setTrustedProxyList("lb.internal");
		interceptor.setTrustForwardedFor(true);

		final var exc = new Request.Builder().header(X_FORWARDED_FOR, "198.51.100.7").buildExchange();
		exc.setRemoteAddrIp("10.0.0.2");

		assertEquals("10.0.0.2", interceptor.getClientIp(exc));
	}

	@Test
	void hostNameInTrustedProxyListDoesNotMatchInXForwardedFor() {
		final var interceptor = new RateLimitInterceptor();
		interceptor.setTrustedProxyList("10.0.0.2,lb.internal");
		interceptor.setTrustForwardedFor(true);

		final var exc = new Request.Builder().header(X_FORWARDED_FOR, "192.0.2.3, lb.internal").buildExchange();
		exc.setRemoteAddrIp("10.0.0.2");

		assertEquals("lb.internal", interceptor.getClientIp(exc));
	}

	@Test
	void getClientIpTrustedProxyListWithOnlyTrustedAddressesUsesThePeer() {
		final var interceptor = new RateLimitInterceptor();
		interceptor.setTrustedProxyList("10.0.0.1,10.0.0.2");
		interceptor.setTrustForwardedFor(true);

		final var exc = new Request.Builder().header(X_FORWARDED_FOR, "10.0.0.2, 10.0.0.1").buildExchange();
		exc.setRemoteAddrIp("10.0.0.1");

		assertEquals("10.0.0.1", interceptor.getClientIp(exc));
	}

	@Test
	void getClientIpXForwardedForIsSmallerAsProxiesList() {
		RateLimitInterceptor interceptor = new RateLimitInterceptor();
		interceptor.setTrustedProxyList("10.0.0.1,172.0.0.1");
		interceptor.setTrustForwardedFor(true);

		Exchange exc = new Request.Builder().buildExchange();
		exc.getRequest().getHeader().add(X_FORWARDED_FOR, "	134.3.7.8");
		exc.setRemoteAddrIp("192.168.2.1");

		assertEquals("192.168.2.1",interceptor.getClientIp(exc));
	}

	/**
	 * The X-Forwarded-For entries match the trusted proxies but there is no entry left for the client.
	 */
	@ParameterizedTest
	@ValueSource(strings = {"10.0.0.2", "10.0.0.1,10.0.0.2"})
	void getClientIpXForwardedForHasOnlyTrustedProxies(String xForwardedFor) {
		final var interceptor = new RateLimitInterceptor();
		interceptor.setTrustedProxyList("10.0.0.1,10.0.0.2");
		interceptor.setTrustForwardedFor(true);

		final var exc = new Request.Builder().header(X_FORWARDED_FOR, xForwardedFor).buildExchange();
		exc.setRemoteAddrIp("192.168.2.1");

		assertEquals("192.168.2.1", interceptor.getClientIp(exc));
	}

	@Test
	void keyExpressionWithoutValueAndShortForwardedForFallsBackToRemoteIp() throws Exception {
		final var interceptor = new RateLimitInterceptor(ofMinutes(1), 1);
		interceptor.setKeyExpression("headers['X-Api-Key']");
		interceptor.setTrustedProxyList("10.0.0.1,10.0.0.2");
		interceptor.setTrustForwardedFor(true);
		interceptor.init(new DummyTestRouter());

		final var excA = new Request.Builder().header(X_FORWARDED_FOR, "10.0.0.2").buildExchange();
		excA.setRemoteAddrIp("192.0.2.1");
		final var excB = new Request.Builder().header(X_FORWARDED_FOR, "10.0.0.2").buildExchange();
		excB.setRemoteAddrIp("192.0.2.2");

		assertMissingKeysCountedPerClientIp(interceptor, excA, excB);
	}

	@Test
	void getOneBeforeTrustworthyProxyTest() {
		assertEquals("c", getOneBeforeTrustworthyProxy(Arrays.asList("a","b","c"),0));
		assertEquals("b", getOneBeforeTrustworthyProxy(Arrays.asList("a","b","c"),1));
		assertEquals("a", getOneBeforeTrustworthyProxy(Arrays.asList("a","b","c"),2));
	}


	@Test
	void rateLimitInitWithoutKeyExpression() {
		new RateLimitInterceptor().init();
	}

	@Test
	void warnsWhenForwardedForTrustedButProxyCountZero() throws Exception {
		final var interceptor = new RateLimitInterceptor();
		interceptor.setTrustForwardedFor(true);
		interceptor.setTrustedProxyCount(0);

		final var warnings = proxyCountWarnings(interceptor);

		assertEquals(1, warnings.size());
		assertEquals(Level.WARN, warnings.getFirst().getLevel());
	}

	@Test
	void noProxyCountWarningForCountOne() throws Exception {
		final var interceptor = new RateLimitInterceptor();
		interceptor.setTrustForwardedFor(true);
		interceptor.setTrustedProxyCount(1);

		assertTrue(proxyCountWarnings(interceptor).isEmpty());
	}

	@Test
	void noProxyCountWarningWithTrustedProxyList() throws Exception {
		final var interceptor = new RateLimitInterceptor();
		interceptor.setTrustForwardedFor(true);
		interceptor.setTrustedProxyCount(0);
		interceptor.setTrustedProxyList("10.0.0.1");

		assertTrue(proxyCountWarnings(interceptor).isEmpty());
	}

	@Test
	void noProxyCountWarningWithoutTrustForwardedFor() throws Exception {
		final var interceptor = new RateLimitInterceptor();
		interceptor.setTrustedProxyCount(0);

		assertTrue(proxyCountWarnings(interceptor).isEmpty());
	}

	@Test
	void noProxyCountWarningWithoutProxyCount() throws Exception {
		final var interceptor = new RateLimitInterceptor();
		interceptor.setTrustForwardedFor(true);

		assertTrue(proxyCountWarnings(interceptor).isEmpty());
	}

	private static List<LogEvent> proxyCountWarnings(RateLimitInterceptor interceptor) throws Exception {
		return captureLog(() -> {
			interceptor.init(new DummyTestRouter());
			return null;
		}).eventsContaining("trustedProxyCount");
	}


	/*

	There may be multiple X-Forwarded-For headers present in a request.

	It is insufficient to use only one of multiple X-Forwarded-For headers.

	X-Forwarded-For: 2001:db8:85a3:8d3:1319:8a2e:370:7348

X-Forwarded-For: 203.0.113.195

X-Forwarded-For: 203.0.113.195, 2001:db8:85a3:8d3:1319:8a2e:370:7348

X-Forwarded-For: 203.0.113.195,2001:db8:85a3:8d3:1319:8a2e:370:7348,150.172.238.178


	 */

	@NotNull
	private static Exchange getExchange() throws URISyntaxException {
		final Exchange exc = new Exchange(null);
		exc.setRequest(new Request.Builder().get("/").header("accept","*/*").build());
		exc.setResponse(Response.ok().build());
		exc.setRemoteAddrIp("192.168.1.100");
		return exc;
	}
}
