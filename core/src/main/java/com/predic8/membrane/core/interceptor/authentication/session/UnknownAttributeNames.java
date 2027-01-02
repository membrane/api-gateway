/* Copyright 2027 predic8 GmbH, www.predic8.com

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

   http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License. */
package com.predic8.membrane.core.interceptor.authentication.session;

import org.slf4j.*;

import java.util.*;
import java.util.concurrent.*;

/**
 * Warns about custom user data providers that do not implement {@link UserDataProvider#getAttributeNames()}, once per
 * class, because the method is called for every request.
 */
final class UnknownAttributeNames {

	private static final Logger log = LoggerFactory.getLogger(UnknownAttributeNames.class);

	private static final Set<String> warned = ConcurrentHashMap.newKeySet();

	private UnknownAttributeNames() {}

	static void warnOnce(Class<?> provider) {
		if (warned.add(provider.getName()))
			log.warn("{} does not implement getAttributeNames(). If the logged-in user does not have a header attribute, such a header sent by the client may reach the backend. Implement the method, or remove these headers with a headerFilter in front of the login plugin.", provider.getName());
	}
}
