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
package com.predic8.membrane.core.proxies;

import com.predic8.membrane.core.interceptor.*;
import com.predic8.membrane.core.router.*;
import com.predic8.membrane.core.stats.*;
import com.predic8.membrane.core.util.*;

import java.util.*;

/**
 * Should not know anything about HTTP
 */
public interface Proxy extends Cloneable {

	List<Interceptor> getFlow();

	void setFlow(List<Interceptor> interceptors);

	RuleKey getKey();

	void setKey(RuleKey ruleKey);

	void setName(String name);

	String getName();

	void setId(String id);

	String getId();

	/**
	 * An id is used in URLs like <code>internal://&lt;id&gt;/</code>, so it is restricted to the characters that
	 * never need encoding there: the unreserved characters of RFC 3986.
	 *
	 * @return the id
	 * @throws ConfigurationException if the id contains other characters or is empty
	 */
	static String checkId(String id) {
		if (id == null || isValidId(id))
			return id;
		throw new ConfigurationException("Invalid id '%s': an id may only contain letters, digits and '-', '.', '_', '~'.".formatted(id));
	}

	/**
	 * @see #checkId(String)
	 */
	static boolean isValidId(String id) {
		return id.matches("[A-Za-z0-9._~-]+");
	}

	RuleStatisticCollector getStatisticCollector();

	void init(Router router);

	boolean isTargetAdjustHostHeader();

	boolean isActive();

	String getErrorState();

	Proxy clone() throws CloneNotSupportedException;

	String getProtocol();

	/**
	 * @return Kind of the API in the startup log, e.g. <code>Service:</code>
	 */
	default String getKindLabel() {
		return "Proxy:";
	}

	/**
	 * @return What identifies the API in the startup log, e.g. its name and URL
	 */
	default String getStartupLabel() {
		return getName();
	}

	/**
	 * @return Further lines for the startup log, e.g. the OpenAPI documents or the WSDL. Starts with a line break, or
	 * is empty.
	 */
	default String getStartupDetails() {
		return "";
	}
}
