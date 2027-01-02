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

import com.predic8.membrane.core.*;
import com.predic8.membrane.core.transport.http.*;
import com.predic8.membrane.core.transport.http.client.*;
import org.junit.jupiter.api.*;
import org.mockito.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DynamicRegistrationTest {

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
		final var registration = new DynamicRegistration();
		registration.setHttpClientConfiguration(config);

		registration.init(router);

		final var used = ArgumentCaptor.forClass(HttpClientConfiguration.class);
		verify(factory).createClient(used.capture());
		return used.getValue();
	}
}
