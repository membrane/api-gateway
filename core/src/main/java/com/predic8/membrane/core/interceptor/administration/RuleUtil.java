/* Copyright 2012 predic8 GmbH, www.predic8.com

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

   http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License. */

package com.predic8.membrane.core.interceptor.administration;

import com.predic8.membrane.core.exchange.snapshots.*;
import com.predic8.membrane.core.interceptor.administration.RuleUtil.Resolution.*;
import com.predic8.membrane.core.proxies.*;
import com.predic8.membrane.core.router.*;

import java.util.*;

public class RuleUtil {

	/**
	 * The proxies an identifier refers to, see {@link #resolveRuleIdentifier(Router, String)}.
	 */
	public sealed interface Resolution {
		record Found(Proxy proxy) implements Resolution {}

		/**
		 * Several proxies have the name and port the identifier gives.
		 */
		record Ambiguous(List<Proxy> proxies) implements Resolution {}

		record NotFound() implements Resolution {}
	}

	/**
	 * The id of a proxy or, for a proxy without id, its name and port. The port is '*' for a proxy without port, so
	 * the identifier of a proxy without id always contains a ':' and never equals an id, see {@link Proxy#checkId}.
	 */
	public static String getRuleIdentifier(Proxy proxy) {
		if (proxy.getId() != null)
			return proxy.getId();
		return nameAndPort(proxy);
	}

	/**
	 * For pages that only show a proxy. Besides the identifiers {@link #resolveRuleIdentifier(Router, String)}
	 * resolves, takes the name and port of a proxy with id, because exchanges from a persistent store know only name
	 * and port, see {@link FakeProxy}. If the identifier is ambiguous, the first of its proxies.
	 */
	public static Proxy findRuleByIdentifier(Router router, String identifier) {
		final var current = resolveRuleIdentifier(router, identifier);
		final var resolution = current instanceof NotFound && identifier != null
				? proxiesWithNameAndPort(router.getRuleManager().getRules(), identifier, true)
				: current;
		return switch (resolution) {
			case Found(var proxy) -> proxy;
			case Ambiguous(var proxies) -> proxies.getFirst();
			case NotFound() -> null;
		};
	}

	/**
	 * Resolves an identifier from {@link #getRuleIdentifier(Proxy)}, for actions that change a proxy. As names are
	 * not unique, several proxies without id can have the same name and port.
	 */
	public static Resolution resolveRuleIdentifier(Router router, String identifier) {
		if (identifier == null)
			return new NotFound();
		final var proxies = router.getRuleManager().getRules();
		for (Proxy proxy : proxies) {
			if (identifier.equals(proxy.getId())) return new Found(proxy);
		}
		return proxiesWithNameAndPort(proxies, identifier, false);
	}

	private static Resolution proxiesWithNameAndPort(List<Proxy> proxies, String identifier, boolean withId) {
		final var matches = proxies.stream()
				.filter(proxy -> (proxy.getId() != null) == withId && identifier.equals(nameAndPort(proxy)))
				.toList();
		return switch (matches.size()) {
			case 0 -> new NotFound();
			case 1 -> new Found(matches.getFirst());
			default -> new Ambiguous(matches);
		};
	}

	private static String nameAndPort(Proxy proxy) {
		final var port = proxy.getKey().getPort();
		return proxy + ":" + (port == -1 ? "*" : port);
	}
}
