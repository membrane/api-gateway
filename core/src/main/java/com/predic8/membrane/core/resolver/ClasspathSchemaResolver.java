/* Copyright 2013 predic8 GmbH, www.predic8.com

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

   http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License. */

package com.predic8.membrane.core.resolver;

import com.google.common.collect.Lists;
import com.predic8.membrane.core.util.functionalInterfaces.*;

import java.io.*;
import java.util.*;

import static com.predic8.membrane.core.util.URIUtil.decodePath;

public class ClasspathSchemaResolver implements SchemaResolver {

	@Override
	public List<String> getSchemas() {
		return Lists.newArrayList("classpath");
	}

	/**
	 * A location is an encoded URI, like the locations {@link ResolverMap#combine} builds, so its path is decoded
	 * once, as the file resolver does. A {@code +} stays a plus.
	 */
	@Override
	public InputStream resolve(String url) throws ResourceRetrievalException {
		final String name;
		try {
			name = decodePath(normalize(url));
		} catch (IllegalArgumentException e) {
			// A malformed escape, like "%zz"
			throw new ResourceRetrievalException(url, e);
		}
		InputStream is = getClass().getResourceAsStream(name);
		if (is == null)
			throw new ResourceRetrievalException(url);
		return is;
	}

	@Override
	public void observeChange(String url, ExceptionThrowingConsumer<InputStream> consumer) {
		throw new RuntimeException("Not implemented");
	}

	private String normalize(String url) {
		if (url.startsWith("classpath:"))
			url = url.substring(10);
		if (url.startsWith("//"))
			url = url.substring(1);
		return url;
	}

	@Override
	public List<String> getChildren(String url) {
		return null;
	}

	@Override
	public long getTimestamp(String url) {
		return 0;
	}


}
