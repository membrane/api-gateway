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

import com.predic8.membrane.core.proxies.*;
import com.predic8.membrane.core.router.*;

import java.util.*;

public class RuleUtil {

	private static final Map<Router, Map<String, Integer>> lastNumbers = new WeakHashMap<>();
	private static final Map<Proxy, String> identifiers = new WeakHashMap<>();

	/**
	 * Returns name:port. APIs can share name and port, so from the second one on a number is appended: name:port#2,
	 * name:port#3, ... An identifier is never handed to another API, so links to a removed API find nothing.
	 */
	public static synchronized String getRuleIdentifier(Router router, Proxy proxy) {
		identifyRules(router);
		return identify(router, proxy);
	}

	public static synchronized Proxy findRuleByIdentifier(Router router, String identifier) {
		for (Proxy proxy : identifyRules(router)) {
			if (identifier.equals(identifiers.get(proxy))) return proxy;
		}
		return null;
	}

	// Identifies all rules in routing order, so numbers follow the routing order whichever API is asked for first.
	private static List<Proxy> identifyRules(Router router) {
		final var rules = List.copyOf(router.getRuleManager().getRules());
		for (Proxy rule : rules)
			identify(router, rule);
		return rules;
	}

	private static String identify(Router router, Proxy proxy) {
		return identifiers.computeIfAbsent(proxy, p -> {
			final var nameAndPort = getNameAndPort(p);
			final int number = lastNumbers.computeIfAbsent(router, r -> new HashMap<>()).merge(nameAndPort, 1, Integer::sum);
			return number == 1 ? nameAndPort : nameAndPort + "#" + number;
		});
	}

	private static String getNameAndPort(Proxy proxy) {
		return proxy.toString() + (proxy.getKey().getPort() == -1 ? "" : ":" + proxy.getKey().getPort());
	}
}
