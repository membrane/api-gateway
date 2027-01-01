/* Copyright 2011 predic8 GmbH, www.predic8.com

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

import com.predic8.membrane.core.exchange.*;
import com.predic8.membrane.core.interceptor.formvalidation.FormValidationInterceptor.*;
import com.predic8.membrane.core.router.*;
import org.junit.jupiter.api.*;

import java.io.ByteArrayOutputStream;
import java.net.*;
import java.nio.charset.Charset;
import java.util.*;
import java.util.zip.GZIPOutputStream;

import static com.predic8.membrane.core.http.Header.CONTENT_ENCODING;
import static com.predic8.membrane.core.http.MimeType.APPLICATION_PROBLEM_JSON;
import static com.predic8.membrane.core.http.MimeType.APPLICATION_X_WWW_FORM_URLENCODED;
import static com.predic8.membrane.core.http.Request.*;
import static com.predic8.membrane.core.interceptor.Outcome.*;
import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

public class FormValidationInterceptorTest {

	@Test
	public void testValidation() throws Exception {
		FormValidationInterceptor interceptor = new FormValidationInterceptor();
		interceptor.init(new DummyTestRouter());

		Field article = new Field();
		article.setName("article");
		article.setRegex("banana|apple");

		Field amount = new Field();
		amount.setName("amount");
		amount.setRegex("\\d+");

		List<Field> fields = new ArrayList<>();
		fields.add(amount);
		fields.add(article);
		interceptor.setFields(fields);

		Exchange exc = getExchange("/buy?article=pizza&amount=five");
		assertEquals(ABORT, interceptor.handleRequest(exc));
		assertEquals(400, exc.getResponse().getStatusCode());

		exc = getExchange("/buy?article=pizza&amount=2");
		assertEquals(ABORT, interceptor.handleRequest(exc));
		assertEquals(400, exc.getResponse().getStatusCode());

		exc = getExchange("/buy?article=banana&amount=five");
		assertEquals(ABORT, interceptor.handleRequest(exc));
		assertEquals(400, exc.getResponse().getStatusCode());

		exc = getExchange("/buy?article=banana&amount=5");
		assertEquals(CONTINUE, interceptor.handleRequest(exc));
	}

	@Test
	void formBodyIsCheckedIfTheUriHasAQuery() throws Exception {
		assertRejected(postForm("/buy?x=1", "article=pizza"));
		assertRejected(postForm("/buy?", "article=pizza"));
		assertRejected(postForm("/buy?article=banana", "article=pizza"));
		assertRejected(postForm("/buy?article=pizza", "article=banana"));
		assertAccepted(postForm("/buy?x=1", "article=banana"));
	}

	@Test
	void everyValueOfARepeatedFieldIsChecked() throws Exception {
		assertRejected(postForm("/buy", "article=banana&article=pizza"));
		assertRejected(getExchange("/buy?article=pizza&article=banana"));
		assertAccepted(postForm("/buy", "article=banana&article=apple"));
	}

	@Test
	void bodyIsStillReadableAfterTheCheck() throws Exception {
		final var exc = postForm("/buy?x=1", "article=banana");
		assertAccepted(exc);
		assertEquals("article=banana", exc.getRequest().getBodyAsStringDecoded());
	}

	@Test
	void responseNamesOnlyTheField() throws Exception {
		final var exc = getExchange("/buy?article=%3Cb%3Epizza");
		assertRejected(exc);
		final var body = exc.getResponse().getBodyAsStringDecoded();
		assertTrue(body.contains("Parameter article is invalid"), body);
		assertFalse(body.contains("banana"), body);
		assertFalse(body.contains("pizza"), body);
		assertFalse(body.contains("<b>"), body);
	}

	@Test
	void everyRejectionIsAProblemDetailsResponse() throws Exception {
		final var requests = Map.of(
				"Parameter article is invalid", postForm("/buy", "article=pizza"),
				"Could not parse the query string or the form!", postForm("/buy", "article=%zz"),
				"The charset of the form is not supported", postForm("/buy", "; charset=utf-16", "article=banana"),
				"The multipart body cannot be read", multipart(part("filename=\"a.txt\"", "banana")));
		for (final var request : requests.entrySet()) {
			for (final var production : List.of(true, false)) {
				final var exc = request.getValue();
				exc.setResponse(null);
				final var interceptor = articleValidation();
				interceptor.getRouter().getConfiguration().setProduction(production);
				assertEquals(ABORT, interceptor.handleRequest(exc));
				assertEquals(400, exc.getResponse().getStatusCode());
				assertEquals(APPLICATION_PROBLEM_JSON, exc.getResponse().getHeader().getContentType());
				final var body = exc.getResponse().getBodyAsStringDecoded();
				assertTrue(body.contains(request.getKey()), body);
			}
		}
	}

	@Test
	void browserGetsAnEscapedHtmlPage() throws Exception {
		final var field = new Field();
		field.setName("<b>article");
		field.setRegex("banana");
		final var interceptor = articleValidation();
		interceptor.setFields(List.of(field));

		final var exc = get("/buy?%3Cb%3Earticle=pizza").header("Accept", "text/html,application/xml;q=0.9").buildExchange();
		assertEquals(ABORT, interceptor.handleRequest(exc));
		assertTrue(exc.getResponse().getHeader().getContentType().startsWith("text/html"));
		final var body = exc.getResponse().getBodyAsStringDecoded();
		assertTrue(body.contains("&lt;b&gt;article"), body);
		assertFalse(body.contains("<b>article"), body);
		assertFalse(body.contains("pizza"), body);
	}

	@Test
	void formWithBrokenContentTypeParameterIsChecked() throws Exception {
		assertRejected(post("/buy").contentType("application/x-www-form-urlencoded; a=b/c").body("article=pizza").buildExchange());
	}

	/**
	 * Some backends ignore the charset, others decode the form with it, before or after percent-decoding.
	 */
	@Test
	void formWithCharsetThatChangesAsciiIsRejected() throws Exception {
		assertRejected(postForm("/buy", "; charset=utf-16", "article=pizza"));
		assertRejected(postForm("/buy", "; charset=utf-16", "%00a%00r%00t%00i%00c%00l%00e=%00p%00i%00z%00z%00a"));
		for (final var charset : List.of("utf-16le", "\"UTF-32\"", "utf-7", "IBM037", "ISO-2022-JP", "unknown"))
			assertRejected(postForm("/buy", "; charset=" + charset, "article=banana"));
	}

	@Test
	void formWithUsualCharsetIsChecked() throws Exception {
		for (final var charset : List.of("UTF-8", "utf8", "\"utf-8\"", "us-ascii", "ISO-8859-1", "windows-1252")) {
			assertAccepted(postForm("/buy", "; charset=" + charset, "article=banana"));
			assertRejected(postForm("/buy", "; charset=" + charset, "article=pizza"));
		}
	}

	/**
	 * Some backends decode the form with the charset, others ignore it and use UTF-8. So a checked value that is not
	 * ASCII is a different text for each: %C3%A9 is one letter in UTF-8, but two characters in ISO-8859-1.
	 */
	@Test
	void nonAsciiValueInAnotherCharsetThanUtf8IsRejected() throws Exception {
		final var interceptor = validation("article", ".*");
		for (final var charset : List.of("ISO-8859-1", "windows-1252", "us-ascii")) {
			for (final var value : List.of("caf%E9", "caf%C3%A9", "caf\u00e9"))
				assertRejected(interceptor, form("; charset=" + charset, "article=" + value));
			for (final var encoding : List.of(ISO_8859_1, UTF_8)) {
				final var partCharset = "\r\nContent-Type: text/plain; charset=" + charset;
				assertRejected(interceptor, multipart("", part("name=\"article\"" + partCharset, "caf\u00e9"), encoding));
				assertRejected(interceptor, multipart("; charset=" + charset, part("name=\"article\"", "caf\u00e9"), encoding));
			}
			assertAccepted(interceptor, form("; charset=" + charset, "article=caf%65"));
		}
	}

	/**
	 * A backend that decodes the name with the charset finds the checked field, one that uses UTF-8 another name.
	 */
	@Test
	void nonAsciiNameInAnotherCharsetThanUtf8IsRejected() throws Exception {
		final var interceptor = validation("gr\u00f6\u00dfe", "\\d+");
		assertRejected(interceptor, form("; charset=ISO-8859-1", "gr%F6%DFe=x"));
		assertRejected(interceptor, form("; charset=ISO-8859-1", "gr%F6%DFe=1"));
		assertRejected(interceptor, form("; charset=ISO-8859-1", "gr%C3%B6%C3%9Fe=1"));
		assertRejected(interceptor, multipart("; charset=ISO-8859-1", part("name=\"gr\u00f6\u00dfe\"", "x"), ISO_8859_1));
		assertRejected(interceptor, multipart("; charset=ISO-8859-1", part("name=\"gr\u00f6\u00dfe\"", "1"), UTF_8));
	}

	@Test
	void nonAsciiFormInUtf8IsChecked() throws Exception {
		final var interceptor = validation("gr\u00f6\u00dfe", "\\p{L}{4}");
		for (final var charset : List.of("", "; charset=UTF-8", "; charset=\"utf-8\"")) {
			assertAccepted(interceptor, form(charset, "gr%C3%B6%C3%9Fe=caf%C3%A9"));
			assertRejected(interceptor, form(charset, "gr%C3%B6%C3%9Fe=caf%C3%A9s"));
			assertAccepted(interceptor, multipart(charset, part("name=\"gr\u00f6\u00dfe\"", "caf\u00e9"), UTF_8));
			assertRejected(interceptor, multipart(charset, part("name=\"gr\u00f6\u00dfe\"", "caf\u00e9s"), UTF_8));
		}
	}

	/**
	 * Only what is checked has to be clear. The query string does not have the charset of the form.
	 */
	@Test
	void uncheckedNonAsciiValueInAnotherCharsetIsAccepted() throws Exception {
		final var interceptor = validation("article", "\\p{L}{4}");
		assertAccepted(interceptor, form("; charset=ISO-8859-1", "article=cafe&other=caf%E9"));
		assertAccepted(interceptor, multipart("; charset=ISO-8859-1", part("name=\"article\"", "cafe")
				+ part("name=\"other\"; filename=\"\u00e9.txt\"\r\nContent-Type: text/plain; charset=ISO-8859-1", "caf\u00e9"), ISO_8859_1));
		assertAccepted(interceptor, postForm("/buy?article=caf%C3%A9", "; charset=ISO-8859-1", "other=1"));
	}

	@Test
	void multipartFieldsAreChecked() throws Exception {
		assertAccepted(multipart(part("name=\"article\"", "banana")));
		assertRejected(multipart(part("name=\"article\"", "pizza")));
		assertRejected(multipart(part("name=article", "pizza")));
		assertRejected(multipart(part("name=\"article\"", "banana") + part("name=\"article\"", "pizza")));
		assertRejected(multipart(part("name=\"article\"; filename=\"a.txt\"", "pizza")));
		assertRejected(multipart("/buy?article=banana", part("name=\"article\"", "pizza")));
	}

	/**
	 * Spring and Rack, for example, read the fields of other multipart types as well.
	 */
	@Test
	void fieldsOfEveryMultipartTypeAreChecked() throws Exception {
		for (final var type : List.of("multipart/mixed", "multipart/related", "Multipart/Mixed", "multipart/x-unknown")) {
			assertAccepted(multipartBody("/buy", type + "; boundary=b", part("name=\"article\"", "banana") + "--b--\r\n"));
			assertRejected(multipartBody("/buy", type + "; boundary=b", part("name=\"article\"", "pizza") + "--b--\r\n"));
			assertRejected(multipartBody("/buy", type + "; boundary=b", "--b\r\nContent-ID: <article>\r\n\r\npizza\r\n--b--\r\n"));
		}
	}

	@Test
	void multipartBodyIsForwardedUnchanged() throws Exception {
		final var body = part("name=\"article\"", "banana") + part("name=\"image\"; filename=\"a;b.png\"", "content") + "--b--\r\n";
		final var exc = multipartBody("/buy", "multipart/form-data; boundary=b", body);
		assertAccepted(exc);
		assertEquals(body, exc.getRequest().getBodyAsStringDecoded());
	}

	@Test
	void multipartWithUnclearFieldNameIsRejected() throws Exception {
		for (final var parameters : List.of(
				"filename=\"a.txt\"",
				"name=\"other\"; name=\"article\"",
				"name=\"other\"; name*=UTF-8''article",
				"name=\"arti\\cle\"",
				"name=\"other\" name=\"article\"",
				"name=\"other\"\r\nContent-Disposition: form-data; name=\"article\"",
				"name=\"other\"\r\nContent-Disposition : form-data; name=\"article\""))
			assertRejected(multipart(part(parameters, "banana")));

		assertRejected(multipart(part("x-name=\"other\"; name=\"article\"", "pizza")));
	}

	/**
	 * Tomcat, for example, decodes the encoded words of RFC 2047, here to "article".
	 */
	@Test
	void multipartWithEncodedWordInFieldNameIsRejected() throws Exception {
		for (final var name : List.of("=?UTF-8?B?YXJ0aWNsZQ==?=", "=?utf-8?q?=61rticle?=", " =?UTF-8?B?YXJ0aWNsZQ==?=", "arti=?UTF-8?B?Y2xl?="))
			assertRejected(multipart(part("name=\"" + name + "\"", "pizza")));

		assertAccepted(multipart(part("name=\"image\"; filename=\"=?UTF-8?B?w7wucG5n?=\"", "content")));
	}

	@Test
	void multipartThatCannotBeSplitIsRejected() throws Exception {
		final var body = part("name=\"article\"", "banana") + "--b--\r\n";
		assertRejected(multipartBody("/buy", "multipart/form-data; boundary=c", body));
		assertRejected(multipartBody("/buy", "multipart/form-data", body));
		assertRejected(multipartBody("/buy", "multipart/form-data; boundary=c; boundary=b", body));
		assertRejected(multipartBody("/buy", "multipart/form-data; boundary=b", body.replace("\r\n", "\n")));
		assertRejected(multipartBody("/buy", "multipart/form-data; boundary=b", part("name=\"article\"", "banana")));
		assertRejected(multipart(part("name=\"article\"\r\nContent-Transfer-Encoding: base64", "banana")));
	}

	/**
	 * Recipients disagree on whether a backslash escapes the quote, so on where the value ends.
	 */
	@Test
	void multipartWithEscapedQuoteIsRejected() throws Exception {
		assertRejected(multipart(part("filename=\"a\\\"; name=article; y=\"; name=\"other\"", "pizza")));
		assertRejected(multipart(part("filename=\"a\\\\\"; name=\"other\"", "pizza")));
	}

	/**
	 * PHP also quotes with single quotes, which may begin anywhere in a parameter.
	 */
	@Test
	void multipartWithSingleQuotesIsRejected() throws Exception {
		for (final var parameters : List.of(
				"name='article'",
				"name='article'; name=\"other\"",
				"name=\"other\"; x='; name=article; y='",
				"x'=1; name=\"other\"; y'=2",
				"filename*=a'b\\'; name=\"other\"; y*='c'"))
			assertRejected(multipart(part(parameters, "pizza")));
	}

	@Test
	void multipartWithUsualFileNamesIsAccepted() throws Exception {
		for (final var fileName : List.of(
				"filename=\"it's.png\"",
				"filename=\"C:\\images\\a.png\"",
				"filename=\"a.png\"; filename*=UTF-8''%C3%BC.png",
				"filename=a.png"))
			assertAccepted(multipart(part("name=\"image\"; " + fileName, "content")));
	}

	/**
	 * Some backends end the header of a part at the first empty line, whatever its line breaks, and read the value
	 * from there.
	 */
	@Test
	void multipartWithBareLineBreakInPartHeaderIsRejected() throws Exception {
		assertRejected(multipart(part("name=\"article\"\n\npizza:x", "banana")));
		assertRejected(multipart(part("name=\"article\"\r\nX-Test: a\r\rpizza", "banana")));
		assertRejected(multipart(part("name=\"other\"\nX-Test: a; name=article", "pizza")));
	}

	/**
	 * PHP and Werkzeug, for example, also accept a delimiter that does not follow a CRLF, so they find another part.
	 */
	@Test
	void fieldAfterADelimiterWithoutCrlfIsRejected() throws Exception {
		for (final var content : List.of("1\n", "1\r", ""))
			assertRejected(multipart(part("name=\"other\"", content + part("name=\"article\"", "pizza"))));
	}

	/**
	 * PHP, for example, reads the parts after the closing delimiter as well.
	 */
	@Test
	void contentAfterTheClosingDelimiterIsRejected() throws Exception {
		final var closed = part("name=\"other\"", "1") + "--b--";
		for (final var epilogue : List.of("\r\n" + part("name=\"article\"", "pizza") + "--b--\r\n", "\r\ntext", "x", " ".repeat(5000) + "x"))
			assertRejected(multipartBody("/buy", "multipart/form-data; boundary=b", closed + epilogue));
		for (final var epilogue : List.of("", "\r\n", "\r\n\r\n", " \t\r\n", " ".repeat(5000)))
			assertAccepted(multipartBody("/buy", "multipart/form-data; boundary=b", closed + epilogue));
	}

	/**
	 * PHP, for example, takes the boundary from the first occurrence of the word, even in another parameter.
	 */
	@Test
	void multipartWithUnclearBoundaryIsRejected() throws Exception {
		final var body = "--b\r\nContent-Disposition: form-data; name=\"other\"\r\n\r\n1\r\n--b--\r\n";
		for (final var parameters : List.of(
				"xboundary=c; boundary=b",
				"XBOUNDARY=c; boundary=b",
				"x=boundary; y=c; boundary=b",
				"x=\"boundary=c\"; boundary=b",
				"x=\"; boundary=c\"; boundary=b",
				"x=\"a\\\"; boundary=c\"; boundary=b",
				"Boundary=b; x=\"boundary=c\"",
				"boundary*=us-ascii''b",
				"boundary= b",
				"boundary=\tb",
				"boundary= \"b\"",
				"boundary =b"))
			assertRejected(multipartBody("/buy", "multipart/form-data; " + parameters, body));
	}

	@Test
	void multipartWithUsualBoundaryIsAccepted() throws Exception {
		for (final var boundary : List.of("Boundary-8F2A", "----WebKitFormBoundaryAbc", "my_boundary"))
			for (final var parameters : List.of("boundary=" + boundary, "boundary=\"" + boundary + "\"", "charset=utf-8; boundary=" + boundary, "boundary=" + boundary + "; x=y"))
				assertAccepted(multipartBody("/buy", "multipart/form-data; " + parameters,
						"--" + boundary + "\r\nContent-Disposition: form-data; name=\"article\"\r\n\r\nbanana\r\n--" + boundary + "--\r\n"));
		assertAccepted(multipartBody("/buy", "multipart/form-data; Boundary=b", part("name=\"article\"", "banana") + "--b--\r\n"));
	}

	/**
	 * PHP and Rack, for example, drop the space.
	 */
	@Test
	void validatedFieldWithLeadingWhitespaceInItsNameIsRejected() throws Exception {
		assertRejected(postForm("/buy", "x=1& article=pizza"));
		assertRejected(postForm("/buy", "+article=pizza"));
		assertRejected(getExchange("/buy?%20article=pizza"));
		assertRejected(post("/buy").body("x=1& article=pizza").buildExchange());
		assertRejected(multipart(part("name=\" article\"", "pizza")));

		assertAccepted(postForm("/buy", "x=1& other=pizza"));
		assertAccepted(post("/buy").body(" text & more text").buildExchange());
	}

	/**
	 * PHP, for example, ends the name at the NUL.
	 */
	@Test
	void validatedFieldWithNulInItsNameIsRejected() throws Exception {
		assertRejected(getExchange("/buy?article%00x=pizza"));
		assertRejected(postForm("/buy", "x=1&article%00=pizza"));
		assertRejected(postForm("/buy", "article\0x=pizza"));
		assertRejected(postForm("/buy", "+article%00=pizza"));
		assertRejected(post("/buy").body("article%00=pizza").buildExchange());
		assertRejected(multipart(part("name=\"article\0x\"", "pizza")));

		assertAccepted(postForm("/buy", "other%00=pizza"));
		assertAccepted(post("/buy").body(new byte[]{'a', 0, '=', '&', 0}).buildExchange());
	}

	/**
	 * Tomcat, for example, decodes the values with the charset of the request, others with that of the part.
	 */
	@Test
	void multipartWithCharsetThatChangesAsciiIsRejected() throws Exception {
		for (final var charset : List.of("ISO-2022-JP", "utf-16", "IBM037", "unknown")) {
			assertRejected(multipartBody("/buy", "multipart/form-data; boundary=b; charset=" + charset, part("name=\"article\"", "banana") + "--b--\r\n"));
			assertRejected(multipart(part("name=\"article\"\r\nContent-Type: text/plain; charset=" + charset, "banana")));
			assertRejected(multipart(part("name=\"article\"\r\nContent-Type: text/plain;;charset=" + charset, "banana")));
			assertAccepted(multipart(part("name=\"other\"; filename=\"a.txt\"\r\nContent-Type: text/plain; charset=" + charset, "content")));
		}
		for (final var charset : List.of("UTF-8", "\"utf-8\"", "ISO-8859-1")) {
			assertAccepted(multipartBody("/buy", "multipart/form-data; boundary=b; charset=" + charset, part("name=\"article\"", "banana") + "--b--\r\n"));
			assertAccepted(multipart(part("name=\"article\"\r\nContent-Type: text/plain; charset=" + charset, "banana")));
		}
	}

	/**
	 * Some backends encode the boundary as ISO-8859-1, others as UTF-8, so each finds other parts.
	 */
	@Test
	void multipartWithNonAsciiBoundaryIsRejected() throws Exception {
		final var isoParts = "--b\u00e9\r\nContent-Disposition: form-data; name=\"article\"\r\n\r\npizza\r\n--b\u00e9--\r\n";
		final var utf8Parts = "--b\u00c3\u00a9\r\nContent-Disposition: form-data; name=\"other\"\r\n\r\nx\r\n--b\u00c3\u00a9--\r\n";
		assertRejected(post("/buy").contentType("multipart/form-data; boundary=\"b\u00e9\"")
				.body((isoParts + utf8Parts).getBytes(ISO_8859_1)).buildExchange());
	}

	/**
	 * Some backends decode the body, others ignore the Content-Encoding and read the encoded bytes, which can contain
	 * another form.
	 */
	@Test
	void encodedFormIsRejected() throws Exception {
		for (final var encoding : List.of("gzip", "deflate", "br", "zstd", "compress", "gzip, gzip", "identity, gzip")) {
			assertRejected(withContentEncoding(encoding, postForm("/buy", "article=banana")));
			assertRejected(withContentEncoding(encoding, multipart(part("name=\"article\"", "banana"))));
			assertRejected(withContentEncoding(encoding, post("/buy").body("article=banana").buildExchange()));
			assertAccepted(withContentEncoding(encoding, post("/buy").contentType("application/json").body("encoded").buildExchange()));
		}
	}

	@Test
	void formInTheFileNameOfAGzipHeaderIsRejected() throws Exception {
		final var gzipped = gzip("&article=pizza&", "article=banana");
		assertRejected(withContentEncoding("gzip", post("/buy").contentType(APPLICATION_X_WWW_FORM_URLENCODED).body(gzipped).buildExchange()));
		assertRejected(withContentEncoding("gzip", post("/buy").body(gzipped).buildExchange()));
	}

	@Test
	void formWithIdentityEncodingIsChecked() throws Exception {
		assertAccepted(withContentEncoding("identity", postForm("/buy", "article=banana")));
		assertRejected(withContentEncoding("identity", postForm("/buy", "article=pizza")));
	}

	@Test
	void emptyBodyWithContentEncodingIsAccepted() throws Exception {
		assertAccepted(withContentEncoding("gzip", get("/buy?article=banana").buildExchange()));
	}

	/** Sets the file name in the header (RFC 1952, 2.3), which decoders skip. */
	private static byte[] gzip(String fileName, String content) throws Exception {
		final var bytes = new ByteArrayOutputStream();
		try (final var gzip = new GZIPOutputStream(bytes)) {
			gzip.write(content.getBytes(UTF_8));
		}
		final var plain = bytes.toByteArray();
		plain[3] = 8; // FLG.FNAME

		final var named = new ByteArrayOutputStream();
		named.write(plain, 0, 10);
		named.write(fileName.getBytes(UTF_8));
		named.write(0);
		named.write(plain, 10, plain.length - 10);
		return named.toByteArray();
	}

	/** Request.Builder.body() removes the field, so it is set afterwards. */
	private static Exchange withContentEncoding(String encoding, Exchange exc) {
		exc.getRequest().getHeader().setValue(CONTENT_ENCODING, encoding);
		return exc;
	}

	/**
	 * Rack, for example, reads the body of a POST without Content-Type as a form.
	 */
	@Test
	void bodyWithoutContentTypeIsCheckedLikeAForm() throws Exception {
		assertRejected(post("/buy").body("article=pizza").buildExchange());
		assertRejected(post("/buy?article=banana").body("x=1&article=pizza").buildExchange());
		assertAccepted(post("/buy").body("article=banana").buildExchange());
	}

	@Test
	void otherBodyWithoutContentTypeIsAccepted() throws Exception {
		for (final var body : List.of("{\"article\": \"pizza\"}", "<article>pizza</article>", "50% off"))
			assertAccepted(post("/buy").body(body).buildExchange());
		assertAccepted(post("/buy").body(new byte[]{0, '%', (byte) 0xff, '=', '&'}).buildExchange());
	}

	@Test
	void invalidPercentEncodingIsAnsweredWith400() throws Exception {
		assertRejected(postForm("/buy", "article=banana&x=%zz"));

		final var exc = getExchange("/buy");
		exc.getRequest().setUri("/buy?article=banana&x=%zz"); // the builder does not accept it
		assertRejected(exc);
	}

	@Test
	void parseErrorDoesNotContainTheValuesOfTheQuery() throws Exception {
		final var exc = getExchange("/buy");
		exc.getRequest().setUri("/buy?password=secret&x=%zz"); // the builder does not accept it
		assertRejected(exc);
		final var body = exc.getResponse().getBodyAsStringDecoded();
		assertTrue(body.contains("/buy?password=***"), body);
		assertFalse(body.contains("secret"), body);
	}

	private static String part(String parameters, String content) {
		return "--b\r\nContent-Disposition: form-data; " + parameters + "\r\n\r\n" + content + "\r\n";
	}

	private static Exchange multipart(String parts) throws URISyntaxException {
		return multipart("/buy", parts);
	}

	private static Exchange multipart(String uri, String parts) throws URISyntaxException {
		return multipartBody(uri, "multipart/form-data; boundary=b", parts + "--b--\r\n");
	}

	private static Exchange multipartBody(String uri, String contentType, String body) throws URISyntaxException {
		return post(uri).contentType(contentType).body(body).buildExchange();
	}

	/** Raw characters of the body are sent in ISO-8859-1. */
	private static Exchange form(String contentTypeParameters, String body) throws URISyntaxException {
		return post("/buy").contentType(APPLICATION_X_WWW_FORM_URLENCODED + contentTypeParameters).body(body.getBytes(ISO_8859_1)).buildExchange();
	}

	private static Exchange multipart(String contentTypeParameters, String parts, Charset encoding) throws URISyntaxException {
		return post("/buy").contentType("multipart/form-data; boundary=b" + contentTypeParameters)
				.body((parts + "--b--\r\n").getBytes(encoding)).buildExchange();
	}

	private static void assertRejected(Exchange exc) {
		assertRejected(articleValidation(), exc);
	}

	private static void assertRejected(FormValidationInterceptor interceptor, Exchange exc) {
		assertEquals(ABORT, interceptor.handleRequest(exc));
		assertEquals(400, exc.getResponse().getStatusCode());
	}

	private static void assertAccepted(Exchange exc) {
		assertAccepted(articleValidation(), exc);
	}

	private static void assertAccepted(FormValidationInterceptor interceptor, Exchange exc) {
		assertEquals(CONTINUE, interceptor.handleRequest(exc));
	}

	private static FormValidationInterceptor articleValidation() {
		return validation("article", "banana|apple");
	}

	private static FormValidationInterceptor validation(String name, String regex) {
		final var field = new Field();
		field.setName(name);
		field.setRegex(regex);

		final var interceptor = new FormValidationInterceptor();
		interceptor.init(new DummyTestRouter());
		interceptor.setFields(List.of(field));
		return interceptor;
	}

	private static Exchange postForm(String uri, String body) throws URISyntaxException {
		return postForm(uri, "", body);
	}

	private static Exchange postForm(String uri, String contentTypeParameters, String body) throws URISyntaxException {
		return post(uri).contentType(APPLICATION_X_WWW_FORM_URLENCODED + contentTypeParameters).body(body).buildExchange();
	}

	private Exchange getExchange(String uri) throws URISyntaxException {
		return get(uri).buildExchange();
	}
}
