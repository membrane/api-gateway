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

package com.predic8.membrane.core.transport.http;

/**
 * The stream ended inside a line of an HTTP message. The message leaves the line out, for the same reason as
 * {@link LineTooLongException}.
 */
public class EOFWhileReadingLineException extends RuntimeException {

	private static final long serialVersionUID = -6998133859472737055L;

	private final String lineSoFar;

	/**
	 * @param lineSoFar the line as far as it was read
	 */
	public EOFWhileReadingLineException(String lineSoFar) {
		super("The stream ended inside a line after %d characters.".formatted(lineSoFar.length()));
		this.lineSoFar = lineSoFar;
	}

	/**
	 * @return the line as far as it was read. It is untrusted and can hold a secret, so log it at debug level only.
	 */
	public String getLineSoFar() {
		return lineSoFar;
	}

}
