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
package com.predic8.membrane.core.interceptor.authentication.session;

import com.predic8.membrane.core.router.Router;

import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;

public interface UserDataProvider {

	void init(Router router);

	/**
	 * @throws NoSuchElementException
	 *             to display an error message as a response
	 * @return a hash map containing the user's attributes (used for the token
	 *         generator or to pass on HTTP headers)
	 */
	Map<String, String> verify(Map<String, String> postData);

	/**
	 * The <i>login</i> plugin calls this for every request, to remove the backend headers of all users from the
	 * request of the client. So it has to be fast and thread safe.
	 *
	 * @return the names of all attributes that {@link #verify(Map)} can return for any user
	 * @throws RuntimeException
	 *             if the names are not known, e.g. because a database is not available. The request is then rejected.
	 */
	default Set<String> getAttributeNames() {
		UnknownAttributeNames.warnOnce(getClass());
		return Set.of();
	}
}
