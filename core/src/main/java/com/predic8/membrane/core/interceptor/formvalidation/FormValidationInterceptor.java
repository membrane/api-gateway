/* Copyright 2011, 2012 predic8 GmbH, www.predic8.com

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

   http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License. */
package com.predic8.membrane.core.interceptor.formvalidation;

import com.predic8.membrane.annot.MCAttribute;
import com.predic8.membrane.annot.MCChildElement;
import com.predic8.membrane.annot.MCElement;
import com.predic8.membrane.annot.Required;
import com.predic8.membrane.core.config.AbstractXmlElement;
import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.http.Request;
import com.predic8.membrane.core.interceptor.AbstractInterceptor;
import com.predic8.membrane.core.interceptor.Outcome;
import com.predic8.membrane.core.multipart.MultipartUtil;
import com.predic8.membrane.core.util.URLParamUtil;
import jakarta.mail.internet.ParseException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import javax.xml.stream.XMLStreamWriter;
import java.io.IOException;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import static com.predic8.membrane.core.exceptions.ProblemDetails.user;
import static com.predic8.membrane.core.http.MimeType.APPLICATION_X_WWW_FORM_URLENCODED;
import static com.predic8.membrane.core.http.MimeType.hasMediaType;
import static com.predic8.membrane.core.http.MimeType.isMultipart;
import static com.predic8.membrane.core.interceptor.Interceptor.Flow.Set.REQUEST_FLOW;
import static com.predic8.membrane.core.interceptor.Outcome.ABORT;
import static com.predic8.membrane.core.interceptor.Outcome.CONTINUE;
import static com.predic8.membrane.core.multipart.MultipartUtil.getFormFields;
import static com.predic8.membrane.core.multipart.MultipartUtil.isAscii;
import static com.predic8.membrane.core.multipart.MultipartUtil.isFormCharset;
import static com.predic8.membrane.core.multipart.MultipartUtil.requiresAscii;
import static com.predic8.membrane.core.util.URLParamUtil.maskQueryValues;
import static com.predic8.membrane.core.util.text.TextUtil.escapeControlCharsForLog;

/**
 * @description <p>Using the formValidation interceptor you can validate the input of HTML forms.</p>
 * <h3>Security Hint</h3>
 * <p>This plugin is an additional filter. The backend must still validate its input, because it may read a form
 * differently. For example, some backends also separate parameters at a semicolon, PHP reads the parameter
 * <code>user.name</code> as <code>user_name</code>, and PHP and Rack read <code>article[]</code> as a list named
 * <code>article</code>. Such parameters are not checked under the name that the backend uses. A form that declares no
 * charset is read as UTF-8, so the backend should use UTF-8 as its default as well.</p>
 * <p>The expressions run on form fields sent by clients. Overlapping quantifiers such as <code>(\w+\s?)*</code>
 * can take a long time on crafted input. See
 * <a href="https://www.membrane-api.io/security/membrane-redos-protection.html">ReDoS Protection</a>.</p>
 * <p>The body of a form is read into memory, including uploaded files that are not checked. To limit its size, place the
 * <code>limit</code> plugin before this one.</p>
 * @yaml <pre><code>
 * api:
 *   port: 2000
 *   flow:
 *     - formValidation:
 *         - name: age
 *           regex: |
 *             \d+
 *         - name: name
 *           regex: |
 *             [a-z]+
 * </code></pre>
 * @topic 3. Security and Validation
 */
@MCElement(name="formValidation", noEnvelope = true)
public class FormValidationInterceptor extends AbstractInterceptor {

	/**
	 * @description A form parameter to validate: if the parameter is present and its value does not
	 * match the given regular expression, the request is rejected. The query string and the form body
	 * (<code>application/x-www-form-urlencoded</code>, <code>multipart/form-data</code> or any other
	 * multipart type) are checked, and every value of a repeated parameter. If the parameter is sent as
	 * a file, its content is checked. A request that does not contain the parameter at all passes. A
	 * multipart body with a part that has no field name is rejected. A body without a Content-Type is
	 * checked like an <code>application/x-www-form-urlencoded</code> one, if it can be read as a form.
	 * A form or a body without a Content-Type is rejected if it has a Content-Encoding, e.g. <code>gzip</code>.
	 * If a form declares another charset than UTF-8, the parameter names and the checked values must be ASCII.
	 */
	@MCElement(name="field", component =false, id="formValidation-field")
	public static class Field extends AbstractXmlElement {
		public String name;
		public String regex;

		private Pattern pattern;

		public boolean matchesSubstring(String input) {
			return pattern.matcher(input).matches();
		}

		@Override
		protected void parseAttributes(XMLStreamReader token) {
			name = token.getAttributeValue("", "name");
			setRegex(token.getAttributeValue("", "regex"));
		}

		@Override
		public void write(XMLStreamWriter out) throws XMLStreamException {
			out.writeStartElement("field");

			out.writeAttribute("regex", regex);
			out.writeAttribute("name", name);

			out.writeEndElement();
		}

		public String getName() {
			return name;
		}

		/**
		 * @description Name of the form parameter.
		 * @example age
		 */
		@Required
		@MCAttribute
		public void setName(String name) {
			this.name = name;
		}

		public String getRegex() {
			return regex;
		}

		/**
		 * @description Java Regular expression
		 * @example \d+
		 */
		@Required
		@MCAttribute
		public void setRegex(String regex) {
			this.regex = regex;
			pattern = Pattern.compile(regex);
		}


	}

	private static final Logger log = LoggerFactory.getLogger(FormValidationInterceptor.class
			.getName());

	private List<Field> fields = new ArrayList<>();

	public FormValidationInterceptor() {
		name = "form validation";
		setAppliedFlow(REQUEST_FLOW);
	}

	@Override
	public Outcome handleRequest(Exchange exc) {
		final var request = exc.getRequest();
		if (!request.isBodyEmpty()) {
			// Recipients may read such a body as a form, whatever it looks like here.
			if (request.getHeader().isContentTypeAmbiguous())
				return reject(exc, "Ambiguous Content-Type");

			final var contentType = request.getHeader().getContentType();
			final var urlEncoded = hasMediaType(APPLICATION_X_WWW_FORM_URLENCODED, contentType);
			if (urlEncoded && !isFormCharset(request.getHeader().getCharset()))
				return reject(exc, "The charset of the form is not supported");

			// Some recipients decode the body, others ignore the Content-Encoding and read the encoded bytes, which can
			// contain another form, e.g. in the file name of a gzip header.
			if ((contentType == null || urlEncoded || isMultipart(contentType)) && isContentEncoded(request))
				return reject(exc, "A form with a Content-Encoding is not supported");
		}

        final Map<String, List<String>> params;
        try {
            params = URLParamUtil.getQueryAndFormParams(router.getConfiguration().getUriFactory(), exc);
        } catch (URISyntaxException | IllegalArgumentException e) {
			user(router.getConfiguration().isProduction(),getDisplayName())
					.detail("Could not parse the query string or the form!", true)
					.topLevel("uri", maskQueryValues(exc.getRequest().getUri()))
					.exception(e)
					.buildAndSetResponse(exc);
			return ABORT;
        }

		if (!isReadTheSameInItsCharset(request))
			return reject(exc, "A form with non-ASCII characters must use the charset UTF-8");

		// Not only form-data: some recipients read the fields of every multipart type.
		if (!request.isBodyEmpty() && isMultipart(request.getHeader().getContentType())) {
			try {
				getFormFields(request, this::isValidated).forEach((name, values) ->
						params.computeIfAbsent(name, k -> new ArrayList<>()).addAll(values));
			} catch (IOException | ParseException e) {
				log.info("Cannot read multipart body: {}", escapeControlCharsForLog(e.getMessage()));
				return reject(exc, "The multipart body cannot be read");
			}
		}

		if (params.keySet().stream().anyMatch(this::mayBeReadAsValidated))
			return reject(exc, "The name of a parameter starts with whitespace or contains a NUL character");

        for (Field f : fields) {
			for (final var value : params.getOrDefault(f.name, List.of())) {
				if ( !f.matchesSubstring(value) ) {
					// Without the value, which may be confidential, and without the expression, which tells what passes
					return reject(exc, "Parameter %s is invalid".formatted(f.name));
				}
			}
		}
		return CONTINUE;
	}

	/**
	 * Checks an urlencoded form, {@link MultipartUtil#getFormFields} does it for multipart. The query string is not
	 * part of it, as the charset applies to the body.
	 */
	private boolean isReadTheSameInItsCharset(Request request) {
		if (request.isBodyEmpty()
			|| !hasMediaType(APPLICATION_X_WWW_FORM_URLENCODED, request.getHeader().getContentType())
			|| !requiresAscii(request.getHeader().getCharset()))
			return true;
		return URLParamUtil.getFormParams(request).entrySet().stream().allMatch(param ->
				isAscii(param.getKey())
				&& (!isValidated(param.getKey()) || param.getValue().stream().allMatch(MultipartUtil::isAscii)));
	}

	private static boolean isContentEncoded(Request request) {
		return !request.getHeader().getContentCodings().stream().allMatch("identity"::equalsIgnoreCase);
	}

	/**
	 * Some recipients drop leading whitespace, and some end the name at a NUL.
	 */
	private boolean mayBeReadAsValidated(String name) {
		final var stripped = name.stripLeading();
		final var nul = stripped.indexOf('\0');
		final var shortened = nul == -1 ? stripped : stripped.substring(0, nul);
		return !shortened.equals(name) && isValidated(shortened);
	}

	private boolean isValidated(String name) {
		return fields.stream().anyMatch(f -> f.name.equals(name));
	}

	private Outcome reject(Exchange exc, String detail) {
		user(router.getConfiguration().isProduction(),getDisplayName())
				.detail(detail, true)
				.buildAndSetResponse(exc);
		return ABORT;
	}

	public List<Field> getFields() {
		return fields;
	}

	/**
	 * @description Specifies the name of the parameter and the regex to match against.
	 */
	@Required
	@MCChildElement
	public void setFields(List<Field> fields) {
		this.fields = fields;
	}

	@Override
	public String getDisplayName() {
		return "form validation";
	}


}
