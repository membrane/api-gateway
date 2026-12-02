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

	/**
	 * Returns name:port. APIs can share name and port, so from the second one on the routing order among them is
	 * appended: name:port#2, name:port#3, ...
	 */
	public static String getRuleIdentifier(Router router, Proxy proxy) {
		return getRuleIdentifier(List.copyOf(router.getRuleManager().getRules()), proxy);
	}

	public static Proxy findRuleByIdentifier(Router router, String identifier) {
		final var rules = List.copyOf(router.getRuleManager().getRules());
		for (Proxy proxy : rules) {
			if (identifier.equals(getRuleIdentifier(rules, proxy))) return proxy;
		}
		return null;
	}

	private static String getRuleIdentifier(List<Proxy> rules, Proxy proxy) {
		final var nameAndPort = getNameAndPort(proxy);
		int occurrence = 0;
		for (Proxy rule : rules) {
			if (!nameAndPort.equals(getNameAndPort(rule)))
				continue;
			occurrence++;
			if (rule == proxy)
				return occurrence == 1 ? nameAndPort : nameAndPort + "#" + occurrence;
		}
		return nameAndPort;
	}

	private static String getNameAndPort(Proxy proxy) {
		return proxy.toString() + (proxy.getKey().getPort() == -1 ? "" : ":" + proxy.getKey().getPort());
	}
}
