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

package com.predic8.membrane.core.interceptor.oauth2.authorizationservice;

import com.predic8.membrane.core.config.security.*;
import com.predic8.membrane.core.exchange.*;
import com.predic8.membrane.core.interceptor.*;
import com.predic8.membrane.core.proxies.*;
import com.predic8.membrane.core.util.ConfigurationException;
import com.predic8.membrane.core.router.*;
import com.predic8.membrane.core.transport.http.*;
import com.predic8.membrane.core.transport.http.client.*;
import org.junit.jupiter.api.*;
import org.mockito.*;

import java.util.*;
import java.util.concurrent.atomic.*;
import java.util.function.*;

import static com.predic8.membrane.core.http.MimeType.APPLICATION_JSON;
import static com.predic8.membrane.core.http.Response.internalServerError;
import static com.predic8.membrane.core.http.Response.ok;
import static com.predic8.membrane.core.interceptor.Outcome.ABORT;
import static com.predic8.membrane.core.interceptor.Outcome.CONTINUE;
import static com.predic8.membrane.core.interceptor.Outcome.RETURN;
import static com.predic8.membrane.core.util.NetworkTestUtil.freePort;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DynamicRegistrationTest {

	private static final String BACKEND_BODY = """
			{"client_id":"abc","client_secret":"secret"}""";

	private final Set<Integer> backendConnections = Collections.synchronizedSet(new HashSet<>()); // hashcodes of all connections the backend received
	private Router router;
	private String backendUrl;

	@BeforeEach
	void setUp() throws Exception {
		final var backendPort = freePort();
		backendUrl = "http://localhost:%d/".formatted(backendPort);
		router = new TestRouter();
		final var sp = new ServiceProxy(new ServiceProxyKey(backendPort), null, 0);
		sp.getFlow().add(new AbstractInterceptor() {
			@Override
			public Outcome handleRequest(Exchange exc) {
				backendConnections.add(((HttpServerHandler) exc.getHandler()).getSrcOut().hashCode());
				if (exc.getRequest().getUri().equals("/error"))
					exc.setResponse(internalServerError().contentType(APPLICATION_JSON).body("{}").build());
				else
					exc.setResponse(ok().contentType(APPLICATION_JSON).body(BACKEND_BODY).build());
				return RETURN;
			}
		});
		router.add(sp);
		router.start();
	}

	@AfterEach
	void tearDown() {
		router.stop();
	}

	/**
	 * @param responseHandler run as the response flow of the registration
	 */
	private DynamicRegistration createRegistration(Function<Exchange, Outcome> responseHandler) {
		final var registration = new DynamicRegistration();
		registration.setFlow(List.of(new AbstractInterceptor() {
			@Override
			public Outcome handleResponse(Exchange exc) {
				return responseHandler.apply(exc);
			}
		}));
		registration.init(router);
		return registration;
	}

	private String retrieve(DynamicRegistration registration) throws Exception {
		return retrieve(registration, backendUrl);
	}

	private static String retrieve(DynamicRegistration registration, String url) throws Exception {
		try (final var in = registration.retrieveOpenIDConfiguration(url)) {
			return new String(in.readAllBytes(), UTF_8);
		}
	}

	@Test
	void returnsBackendResponse() throws Exception {
		assertEquals(BACKEND_BODY, retrieve(createRegistration(exc -> CONTINUE)));
	}

	@Test
	void registersClient() throws Exception {
		final var client = createRegistration(exc -> CONTINUE).registerWithCallbackAt(List.of("http://localhost/callback"), backendUrl);

		assertEquals("abc", client.getClientId());
		assertEquals("secret", client.getClientSecret());
	}

	/**
	 * Logins wait for the registration, so it must not wait forever for an authorization server that does not answer.
	 */
	@Test
	void hasAReadTimeoutByDefault() {
		assertEquals(30_000, getUsedClientConfiguration(null).getConnection().getSoTimeout());

		final var config = new HttpClientConfiguration();
		config.setAdjustHostHeader(false);
		final var used = getUsedClientConfiguration(config);
		assertEquals(30_000, used.getConnection().getSoTimeout());
		assertFalse(used.isAdjustHostHeader());
		assertEquals(0, config.getConnection().getSoTimeout(), "other elements can use the same configuration");
	}

	@Test
	void configuredReadTimeoutIsKept() {
		final var config = new HttpClientConfiguration();
		config.getConnection().setSoTimeout(1234);

		assertSame(config, getUsedClientConfiguration(config));
	}

	private static HttpClientConfiguration getUsedClientConfiguration(HttpClientConfiguration config) {
		final var factory = mock(HttpClientFactory.class);
		final var router = mock(Router.class);
		when(router.getHttpClientFactory()).thenReturn(factory);
		when(router.getConfiguration()).thenReturn(new Configuration());
		final var registration = new DynamicRegistration();
		registration.setHttpClientConfiguration(config);

		registration.init(router);

		final var used = ArgumentCaptor.forClass(HttpClientConfiguration.class);
		verify(factory).createClient(used.capture());
		return used.getValue();
	}

	@Test
	void abortInResponseFlowFails() {
		final var registration = createRegistration(exc -> ABORT);

		assertThrows(RuntimeException.class, () -> retrieve(registration));
	}

	@Test
	void connectionIsReleasedAfterAbortInResponseFlow() throws Exception {
		final var abort = new AtomicBoolean(true);
		final var registration = createRegistration(exc -> abort.get() ? ABORT : CONTINUE);
		assertThrows(RuntimeException.class, () -> retrieve(registration));

		abort.set(false);
		assertEquals(BACKEND_BODY, retrieve(registration));

		assertEquals(1, backendConnections.size());
	}

	@Test
	void unsuccessfulStatusFails() {
		final var registration = createRegistration(exc -> CONTINUE);

		assertThrows(RuntimeException.class, () -> retrieve(registration, backendUrl + "error"));
	}

	@Test
	void connectionIsReleasedAfterUnsuccessfulStatus() throws Exception {
		final var registration = createRegistration(exc -> CONTINUE);
		assertThrows(RuntimeException.class, () -> retrieve(registration, backendUrl + "error"));

		assertEquals(BACKEND_BODY, retrieve(registration));

		assertEquals(1, backendConnections.size());
	}

	@Test
	void exceptionInResponseFlowFails() {
		final var registration = createRegistration(exc -> {
			throw new IllegalStateException("response flow failed");
		});

		assertThrows(RuntimeException.class, () -> retrieve(registration));
	}

	@Test
	void responseReplacedInResponseFlowIsReturned() throws Exception {
		final var registration = createRegistration(exc -> {
			exc.setResponse(ok("replaced").build());
			return CONTINUE;
		});

		assertEquals("replaced", retrieve(registration));
	}

	@Test
	void errorResponseSetInResponseFlowFails() {
		final var registration = createRegistration(exc -> {
			exc.setResponse(internalServerError().build());
			return CONTINUE;
		});

		assertThrows(RuntimeException.class, () -> retrieve(registration));
	}

	/**
	 * An http:// URL is called without TLS, so the client secret would be sent in clear text.
	 */
	@Test
	void anHttpEndpointIsRejectedIfSslIsConfigured() {
		final var registration = new DynamicRegistration();
		registration.setSslParser(new SSLParser());
		registration.init(router);

		assertThrows(ConfigurationException.class, () -> retrieve(registration));
		assertThrows(ConfigurationException.class, () -> registration.registerWithCallbackAt(List.of("http://localhost/callback"), backendUrl));
		assertTrue(backendConnections.isEmpty());
	}

	/**
	 * The flow can change the destination, so it is checked after the flow.
	 */
	@Test
	void anHttpDestinationSetByTheFlowIsRejectedIfSslIsConfigured() {
		final var registration = new DynamicRegistration();
		registration.setSslParser(new SSLParser());
		registration.setFlow(List.of(new AbstractInterceptor() {
			@Override
			public Outcome handleRequest(Exchange exc) {
				exc.setDestinations(List.of(backendUrl));
				return CONTINUE;
			}
		}));
		registration.init(router);

		assertThrows(ConfigurationException.class, () -> retrieve(registration, "https://localhost:1/"));
		assertTrue(backendConnections.isEmpty());
	}
}
