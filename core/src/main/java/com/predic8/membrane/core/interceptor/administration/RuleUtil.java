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
		 * Several proxies have the name and port the identifier gives, either all without id or all with id.
		 */
		record Ambiguous(List<Proxy> proxies) implements Resolution {}

		record NotFound() implements Resolution {}
	}

	public static String getRuleIdentifier(Proxy proxy) {
		if (proxy.getId() != null)
			return proxy.getId();
		return nameAndPort(proxy);
	}

	/**
	 * For pages that only show a proxy: if the identifier is ambiguous, the first of its proxies.
	 */
	public static Proxy findRuleByIdentifier(Router router, String identifier) {
		return switch (resolveRuleIdentifier(router, identifier)) {
			case Found(var proxy) -> proxy;
			case Ambiguous(var proxies) -> proxies.getFirst();
			case NotFound() -> null;
		};
	}

	/**
	 * Resolves an identifier from {@link #getRuleIdentifier(Proxy)}: the id of a proxy or, for a proxy without id,
	 * its name and port. Only if no proxy has the identifier, it is taken as the name and port of a proxy with id,
	 * because exchanges from a persistent store know only name and port, see {@link FakeProxy}. As names are not
	 * unique, several proxies can match in either step.
	 */
	public static Resolution resolveRuleIdentifier(Router router, String identifier) {
		if (identifier == null)
			return new NotFound();
		final var proxies = router.getRuleManager().getRules();
		// An id wins over the name:port identifier of a proxy without id
		for (Proxy proxy : proxies) {
			if (identifier.equals(proxy.getId())) return new Found(proxy);
		}
		final var withoutId = proxiesWithNameAndPort(proxies, identifier, false);
		if (!(withoutId instanceof NotFound))
			return withoutId;
		return proxiesWithNameAndPort(proxies, identifier, true);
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
		return proxy.toString() + (proxy.getKey().getPort() == -1 ? "" : ":" + proxy.getKey().getPort());
	}
}
