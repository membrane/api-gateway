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

import com.predic8.membrane.core.exchange.*;
import com.predic8.membrane.core.http.*;
import com.predic8.membrane.core.interceptor.*;
import com.predic8.membrane.core.proxies.*;
import com.predic8.membrane.core.router.*;
import com.predic8.membrane.core.transport.http.client.*;
import org.apache.commons.io.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.*;
import org.junit.jupiter.params.provider.*;

import java.io.*;
import java.net.*;
import java.util.*;
import java.util.stream.*;

import static com.predic8.membrane.core.http.Header.KEEP_ALIVE;
import static com.predic8.membrane.core.http.Header.SOAP_ACTION;
import static com.predic8.membrane.core.http.MimeType.TEXT_XML_UTF8;
import static com.predic8.membrane.core.http.Request.METHOD_POST;
import static com.predic8.membrane.core.http.Response.ok;
import static com.predic8.membrane.core.interceptor.Outcome.CONTINUE;
import static com.predic8.membrane.core.interceptor.Outcome.RETURN;
import static com.predic8.membrane.core.transport.http.HttpServerHandler.DRAIN_BYTE_LIMIT;
import static com.predic8.membrane.core.transport.http.HttpServerHandler.DRAIN_TIME_LIMIT_MILLIS;
import static com.predic8.membrane.core.util.HttpUtil.MAX_LINE_LENGTH;
import static java.lang.Thread.sleep;
import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static java.nio.charset.StandardCharsets.US_ASCII;
import static org.apache.commons.lang3.StringUtils.countMatches;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.params.provider.Arguments.arguments;

public class HttpKeepAliveTest {

	private HashSet<Integer> hashs; // tracks the hashcodes of all connections used
	private Router service1;
	private ServiceProxy sp1;

	@BeforeEach
	public void setUp() throws Exception {
		hashs = new HashSet<>();

		service1 = new TestRouter();
		sp1 = new ServiceProxy(new ServiceProxyKey("localhost",
				METHOD_POST, ".*", 2003), "thomas-bayer.com", 80);
		sp1.getFlow().add(new AbstractInterceptor(){
			@Override
			public Outcome handleRequest(Exchange exc) {
                try {
                    exc.getRequest().readBody();
                } catch (IOException e) {
                    throw new RuntimeException(e);
                }
                exc.setResponse(ok("OK.").build());
				hashs.add(((HttpServerHandler)exc.getHandler()).getSrcOut().hashCode());
				return RETURN;
			}
		});
		service1.add(sp1);
		service1.start();
	}

	@AfterEach
	public void tearDown() {
		service1.stop();
	}

	private HttpClient createHttpClient(int defaultKeepAliveTimeout) {
		HttpClientConfiguration configuration = createConfig();
		configuration.getConnection().setKeepAliveTimeout(defaultKeepAliveTimeout);
        return new HttpClient(configuration);
	}

	private HttpClientConfiguration createConfig() {
		HttpClientConfiguration hcc = new HttpClientConfiguration();
		hcc.getConnection().setSoTimeout(80); // this tests that connections kept alive do not die after soTimeout
		return hcc;
	}

	private Exchange createExchange() throws IOException, URISyntaxException {
		return new Request.Builder().
				post("http://localhost:2003/axis2/services/BLZService").
				contentType(TEXT_XML_UTF8).
				header(SOAP_ACTION, "").
				body(IOUtils.toByteArray(this.getClass().getResourceAsStream("/getBank.xml"))).
				buildExchange();
	}

	private int issueRequest(HttpClient client) throws Exception {
		var exchange = createExchange();
        client.call(exchange);
		var response = exchange.getResponse();
		response.readBody();
		return response.getStatusCode();
	}

	@Test
	void keepAlive() throws Exception {
		HttpClient client = new HttpClient(createConfig());

		assertEquals(200, issueRequest(client));
		assertEquals(200, issueRequest(client));

		assertEquals(1, hashs.size());
	}

	/**
	 * RFC 9112 2.2: an empty line before the request line is ignored. Here it is a CRLF after the first body that
	 * Content-Length doesn't count, so the second request on the connection is still answered.
	 */
	@Test
	void emptyLineBeforeNextRequestIsIgnored() throws Exception {
		try (final var socket = new Socket("localhost", 2003)) {
			socket.setSoTimeout(5000);
			final var out = socket.getOutputStream();
			out.write("""
					POST /foo HTTP/1.1\r
					Host: localhost:2003\r
					Content-Length: 3\r
					\r
					abc\r
					POST /foo HTTP/1.1\r
					Host: localhost:2003\r
					Content-Length: 3\r
					Connection: close\r
					\r
					abc""".getBytes(US_ASCII));
			out.flush();

			final var responses = new String(socket.getInputStream().readAllBytes(), US_ASCII);
			assertEquals(2, countMatches(responses, "HTTP/1.1 200 "), responses);
		}
	}

	/**
	 * The client's request body fails (invalid chunk size), so its rest is still on the connection. Replacing the
	 * request in the flow drops the failed body from the exchange, but the connection must still not carry another
	 * request, or the rest of the body is parsed as one.
	 */
	@Test
	void connectionClosedWhenReplacedRequestHadFailedBody() throws Exception {
		sp1.getFlow().addFirst(new AbstractInterceptor() {
			@Override
			public Outcome handleRequest(Exchange exc) {
				if (!exc.getRequest().getUri().equals("/foo"))
					return CONTINUE;
				try {
					exc.setRequest(new Request.Builder().post("/replaced").build());
				} catch (URISyntaxException e) {
					throw new RuntimeException(e);
				}
				return CONTINUE;
			}
		});

		final var responses = sendRaw("""
				POST /foo HTTP/1.1\r
				Host: localhost:2003\r
				Transfer-Encoding: chunked\r
				\r
				zz\r
				POST /smuggled HTTP/1.1\r
				Host: localhost:2003\r
				Content-Length: 0\r
				Connection: close\r
				\r
				""");
		assertTrue(responses.startsWith("HTTP/1.1 200 "), responses);
		assertEquals(1, countMatches(responses, "HTTP/1.1 "), responses); // nothing parsed from the rest of the body
		assertTrue(responses.contains("Connection: close"), responses);
	}

	/**
	 * As above, but the failed body is replaced in place and a later step, e.g. <code>call</code> copying the
	 * callout's headers or <code>setHeader</code>, writes <code>Connection: keep-alive</code> on the request.
	 */
	@Test
	void connectionClosedWhenFailedBodyWasReplacedAndConnectionHeaderOverwritten() throws Exception {
		sp1.getFlow().addFirst(new AbstractInterceptor() {
			@Override
			public Outcome handleRequest(Exchange exc) {
				if (!exc.getRequest().getUri().equals("/foo"))
					return CONTINUE;
				exc.getRequest().setBodyContent("replaced".getBytes(US_ASCII));
				exc.getRequest().getHeader().setConnection("keep-alive");
				return CONTINUE;
			}
		});

		final var responses = sendRaw("""
				POST /foo HTTP/1.1\r
				Host: localhost:2003\r
				Transfer-Encoding: chunked\r
				\r
				zz\r
				POST /smuggled HTTP/1.1\r
				Host: localhost:2003\r
				Content-Length: 0\r
				Connection: close\r
				\r
				""");
		assertTrue(responses.startsWith("HTTP/1.1 200 "), responses);
		assertEquals(1, countMatches(responses, "HTTP/1.1 "), responses); // nothing parsed from the rest of the body
		assertTrue(responses.contains("Connection: close"), responses);
	}

	/**
	 * A body of unknown length set by the flow fails when it is discarded unread. The body read from the connection
	 * is complete, though, so replacing the flow's body must not close the connection.
	 */
	@Test
	void connectionKeptAliveWhenUnreadFlowBodyIsReplaced() throws Exception {
		sp1.getFlow().addFirst(new AbstractInterceptor() {
			@Override
			public Outcome handleRequest(Exchange exc) {
				final var request = exc.getRequest();
				request.setBody(new Body(new ByteArrayInputStream("unread".getBytes(US_ASCII))));
				request.setBodyContent("replaced".getBytes(US_ASCII));
				return CONTINUE;
			}
		});

		final var responses = sendRaw("""
				POST /foo HTTP/1.1\r
				Host: localhost:2003\r
				Content-Length: 0\r
				\r
				POST /foo HTTP/1.1\r
				Host: localhost:2003\r
				Content-Length: 0\r
				Connection: close\r
				\r
				""");
		assertEquals(2, countMatches(responses, "HTTP/1.1 200 "), responses);
	}

	/**
	 * A response body that failed belongs to the backend connection. Replacing it in the response flow must not
	 * close the client connection, which is in step.
	 */
	@Test
	void connectionKeptAliveWhenFailedResponseBodyIsReplaced() throws Exception {
		sp1.getFlow().addFirst(new AbstractInterceptor() {
			@Override
			public Outcome handleResponse(Exchange exc) {
				final var response = exc.getResponse();
				response.setBody(new Body(ThrowingInputStream.closedChannel("partial"), 100));
				response.setBodyContent("replaced".getBytes(US_ASCII));
				return CONTINUE;
			}
		});

		final var responses = sendRaw("""
				POST /foo HTTP/1.1\r
				Host: localhost:2003\r
				Content-Length: 0\r
				\r
				POST /foo HTTP/1.1\r
				Host: localhost:2003\r
				Content-Length: 0\r
				Connection: close\r
				\r
				""");
		assertEquals(2, countMatches(responses, "HTTP/1.1 200 "), responses);
	}

	/**
	 * RFC 9110 10.1.1: a client that sent <code>Expect: 100-continue</code> may send the body without waiting for
	 * <code>100 Continue</code>. When the flow answers without requesting the body, the body is not read, so the
	 * connection must be closed, or a body arriving after the response is parsed as the next request.
	 */
	@Test
	void connectionClosedWhenExpectedBodyWasNotRequested() throws Exception {
		sp1.getFlow().addFirst(new AbstractInterceptor() {
			@Override
			public Outcome handleRequest(Exchange exc) {
				exc.setResponse(ok("OK.").build()); // without requesting the body
				return RETURN;
			}
		});

		try (final var socket = new Socket("localhost", 2003)) {
			socket.setSoTimeout(3000);
			final var out = socket.getOutputStream();
			out.write("""
					POST /foo HTTP/1.1\r
					Host: localhost:2003\r
					Expect: 100-continue\r
					Content-Length: 10\r
					\r
					""".getBytes(US_ASCII));
			out.flush();

			final var in = socket.getInputStream();
			final var header = readHeaderSection(in);
			assertTrue(header.startsWith("HTTP/1.1 200 "), header); // no 100 Continue: the body was not requested
			assertTrue(header.contains("Connection: close"), header);
			in.readAllBytes(); // the response body, then the end of the stream; times out if the connection stays open
		}
	}

	/**
	 * RFC 9112 2.2: a bare LF ends a line. The request is answered without the client sending another byte after
	 * the empty line that ends the header section (#3378).
	 */
	@Test
	void bareLfRequestIsAnswered() throws Exception {
		final var response = sendRaw("POST /foo HTTP/1.1\nHost: localhost:2003\nContent-Length: 0\nConnection: close\n\n");
		assertTrue(response.startsWith("HTTP/1.1 200 "), response);
	}

	/**
	 * RFC 9112 2.2: a bare CR is rejected instead of being read as a line terminator (#3378). Before, the CR ended
	 * the line and the byte after it was dropped, so each of these requests was answered with 200.
	 */
	@ParameterizedTest
	@ValueSource(strings = {
			"POST /foo HTTP/1.1\r_Host: localhost:2003\r\nContent-Length: 0\r\nConnection: close\r\n\r\n",
			"POST /foo HTTP/1.1\r\nHost: localhost:2003\r\nX-A: 1\r X-B: 2\r\nContent-Length: 0\r\nConnection: close\r\n\r\n",
			"POST /foo HTTP/1.1\n\rHost: localhost:2003\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
	})
	void bareCrIsRejected(String request) throws Exception {
		final var response = sendRaw(request);
		assertTrue(response.startsWith("HTTP/1.1 400 "), response);
	}

	/**
	 * The rest of a request body left unread on the connection would be read as the next request, so the
	 * connection is closed. The response says so, whichever plugin left the body unread.
	 */
	@Test
	void responseToRequestWithUnreadBodyAnnouncesClose() throws Exception {
		sp1.getFlow().addFirst(new AbstractInterceptor() {
			@Override
			public Outcome handleRequest(Exchange exc) {
				exc.getRequest().getBody().readUpTo(3);
				exc.setResponse(Response.statusCode(403).build());
				return RETURN;
			}
		});

		final var response = sendRaw("POST /foo HTTP/1.1\r\nHost: localhost:2003\r\nContent-Length: 10\r\n\r\n0123456789");

		assertTrue(response.startsWith("HTTP/1.1 403 "), response);
		assertTrue(response.toLowerCase().contains("\r\nconnection: close\r\n"), response);
	}

	/**
	 * RFC 9112 9.6: closing a connection with unread request data makes the TCP stack reset it, and the reset can
	 * discard the response before the client has read it. The server reads and discards the rest of the request
	 * before it closes, so a client that is still sending its body when the response arrives is not reset (#3857).
	 */
	@Test
	void unreadRequestBodyIsDrainedBeforeClose() throws Exception {
		rejectBodyWithoutReadingIt();

		try (final var socket = new Socket("localhost", 2003)) {
			socket.setSoTimeout(3000);
			sendStartOfLargeRequest(socket.getOutputStream(), "POST /foo HTTP/1.1\r\nHost: localhost:2003\r\nContent-Length: 500000\r\n\r\n");

			final var header = readHeaderSection(socket.getInputStream());
			assertTrue(header.startsWith("HTTP/1.1 413 "), header);
			assertTrue(header.contains("Connection: close"), header);

			keepSending(socket.getOutputStream());
		}
	}

	/**
	 * As above, for requests that are rejected before their body is read (#3857).
	 */
	@ParameterizedTest
	@MethodSource("requestsRejectedBeforeTheirBody")
	void inputIsDrainedAfterRequestIsRejected(String requestLine, String framingField, int status) throws Exception {
		try (final var socket = new Socket("localhost", 2003)) {
			socket.setSoTimeout(3000);
			sendStartOfLargeRequest(socket.getOutputStream(), "%s\r\nHost: localhost:2003\r\n%s\r\n\r\n".formatted(requestLine, framingField));

			final var header = readHeaderSection(socket.getInputStream());
			assertTrue(header.startsWith("HTTP/1.1 %d ".formatted(status)), header);

			keepSending(socket.getOutputStream());
		}
	}

	static Stream<Arguments> requestsRejectedBeforeTheirBody() {
		return Stream.of(
				arguments("POST /foo HTTP/1.1", "Transfer-Encoding: chunked, chunked", 400),
				arguments("POST /foo HTTP/1.1", "Transfer-Encoding: gzip, chunked", 501),
				arguments("POST /foo HTTP/2.0", "Content-Length: 500000", 505),
				arguments("PO.ST /foo HTTP/1.1", "Content-Length: 500000", 501));
	}

	/**
	 * A client that neither sends nor closes its side does not hold the server thread longer than the drain's time
	 * limit.
	 */
	@Test
	void drainingStopsAfterTimeLimit() throws Exception {
		rejectBodyWithoutReadingIt();

		try (final var socket = new Socket("localhost", 2003)) {
			socket.setSoTimeout(3000);
			final var out = socket.getOutputStream();
			sendStartOfLargeRequest(out, "POST /foo HTTP/1.1\r\nHost: localhost:2003\r\nContent-Length: 500000\r\n\r\n");
			socket.getInputStream().readAllBytes(); // the response, then the end of the stream: the server shut down its output

			sleep(DRAIN_TIME_LIMIT_MILLIS + 1000);
			assertThrows(IOException.class, () -> keepSending(out)); // the server has closed the connection and resets it
		}
	}

	/**
	 * A client that keeps sending is cut off after the drain's byte limit, whether the response was sent without
	 * reading the body (413) or the request was rejected before its body (501).
	 */
	@ParameterizedTest
	@ValueSource(strings = {"Content-Length: 100000000", "Transfer-Encoding: gzip, chunked"})
	void drainingStopsAfterByteLimit(String framingField) throws Exception {
		rejectBodyWithoutReadingIt();

		try (final var socket = new Socket("localhost", 2003)) {
			socket.setSoTimeout(3000);
			final var out = socket.getOutputStream();
			sendStartOfLargeRequest(out, "POST /foo HTTP/1.1\r\nHost: localhost:2003\r\n%s\r\n\r\n".formatted(framingField));
			readHeaderSection(socket.getInputStream());

			// Writing 64 times the limit, more than the socket buffers hold, takes far less than the drain's time limit on a local connection.
			assertThrows(IOException.class, () -> {
				final var chunk = new byte[8192];
				for (var written = 0L; written < 64L * DRAIN_BYTE_LIMIT; written += chunk.length)
					out.write(chunk);
			});
		}
	}

	/**
	 * Answers 413 after abandoning a request body longer than 1 KB, which leaves the body unread on the connection.
	 */
	private void rejectBodyWithoutReadingIt() {
		sp1.getFlow().addFirst(new AbstractInterceptor() {
			@Override
			public Outcome handleRequest(Exchange exc) {
				exc.getRequest().getBody().readUpTo(1024);
				exc.setResponse(Response.statusCode(413).build());
				return RETURN;
			}
		});
	}

	/**
	 * Sends the head of a request and the first 64 KB of its body, more than the server buffers.
	 */
	private static void sendStartOfLargeRequest(OutputStream out, String head) throws IOException {
		out.write(head.getBytes(ISO_8859_1));
		out.write(new byte[64 * 1024]);
		out.flush();
	}

	/**
	 * Writes small chunks for about 300 ms, like a client that is still sending its body when the response arrives.
	 * Writing fails once the server has closed the connection and reset it.
	 */
	private static void keepSending(OutputStream out) throws Exception {
		for (var i = 0; i < 30; i++) {
			out.write(new byte[1024]);
			out.flush();
			sleep(10);
		}
	}

	/**
	 * RFC 9112 3: a request line that is not "method SP request-target SP HTTP-version", or whose method is not a
	 * token, is answered with 400 (#3378). Before, these lines were routed, answered with 501, or the connection was
	 * closed without a response.
	 */
	@ParameterizedTest
	@ValueSource(strings = {
			"POST /a b HTTP/1.1",
			"POST /foo HTTP/abc",
			"POST /foo HTTP/1.1 ",
			"POST /foo",
			"POST\t/foo HTTP/1.1",
			"POST /a\u0085b HTTP/1.1",
			"P@ST /foo HTTP/1.1"
	})
	void invalidRequestLineIsRejected(String requestLine) throws Exception {
		final var response = sendRaw(requestLine + "\r\nHost: localhost:2003\r\nContent-Length: 0\r\nConnection: close\r\n\r\n");
		assertTrue(response.startsWith("HTTP/1.1 400 "), response);
	}

	/**
	 * RFC 9110 15.6.6: a major version other than 1 is answered with 505 (#3378).
	 */
	@Test
	void unsupportedHttpVersionIsRejected() throws Exception {
		final var response = sendRaw("POST /foo HTTP/2.0\r\nHost: localhost:2003\r\nContent-Length: 0\r\nConnection: close\r\n\r\n");
		assertTrue(response.startsWith("HTTP/1.1 505 "), response);
	}

	/**
	 * RFC 9112 3: a request line longer than the server wishes to parse is answered with 414 (#3382).
	 */
	@Test
	void tooLongRequestLineIsRejected() throws Exception {
		// Exactly the bytes the server reads before it gives up: unread input would make it reset the connection
		final var response = sendRaw("GET /" + "a".repeat(MAX_LINE_LENGTH - 5));
		assertTrue(response.startsWith("HTTP/1.1 414 "), response);
		assertTrue(response.contains("Connection: close"), response);
	}

	/**
	 * RFC 6585 5: a header field line that is too long is answered with 431 (#3382).
	 */
	@Test
	void tooLongHeaderLineIsRejected() throws Exception {
		// Exactly the bytes the server reads before it gives up: unread input would make it reset the connection
		final var response = sendRaw("GET /foo HTTP/1.1\r\nHost: localhost:2003\r\nX-Big: " + "b".repeat(MAX_LINE_LENGTH - 7));
		assertTrue(response.startsWith("HTTP/1.1 431 "), response);
		assertTrue(response.contains("Connection: close"), response);
	}

	/**
	 * A client may still be sending the rest of its request when the rejection arrives. Closing the connection while
	 * input is unread resets it, so the client fails to send and may report that instead of the rejection.
	 */
	@ParameterizedTest
	@MethodSource("tooLongLines")
	void clientCanFinishSendingAfterRejectionOfTooLongLine(String request, String expectedStatusLine) throws Exception {
		try (final var socket = new Socket("localhost", 2003)) {
			socket.setSoTimeout(3000);
			final var out = socket.getOutputStream();
			out.write((request + "\r\nX-More: more").getBytes(ISO_8859_1));
			out.flush();

			final var response = new String(socket.getInputStream().readAllBytes(), US_ASCII);
			assertTrue(response.startsWith(expectedStatusLine), response);

			final var moreInput = ("X-More: " + "c".repeat(1000) + "\r\n").getBytes(ISO_8859_1);
			for (var i = 0; i < 100; i++) {
				out.write(moreInput);
				out.flush();
			}
		}
	}

	static List<Arguments> tooLongLines() {
		return List.of(
				Arguments.of("GET /" + "a".repeat(MAX_LINE_LENGTH) + " HTTP/1.1", "HTTP/1.1 414 "),
				Arguments.of("GET /foo HTTP/1.1\r\nX-Big: " + "b".repeat(MAX_LINE_LENGTH), "HTTP/1.1 431 "));
	}

	/**
	 * RFC 9110 9.3.2: a response to HEAD has no content, also when the request is rejected while it is read.
	 */
	@ParameterizedTest
	@MethodSource("rejectedHeadRequests")
	void rejectedHeadRequestIsAnsweredWithoutBody(String request) throws Exception {
		final var response = sendRaw(request);
		assertTrue(response.startsWith("HTTP/1.1 4") || response.startsWith("HTTP/1.1 5"), response);
		assertTrue(response.endsWith("\r\n\r\n"), response);
	}

	static List<String> rejectedHeadRequests() {
		return List.of(
				"HEAD /foo HTTP/1.1\r\nHost: localhost:2003\r\nX-Big: " + "b".repeat(MAX_LINE_LENGTH - 7),
				"HEAD /foo HTTP/2.0\r\nHost: localhost:2003\r\n\r\n",
				"HEAD /foo HTTP/1.1\r\nHost: localhost:2003\r\nTransfer-Encoding: gzip, chunked\r\n\r\n",
				"HEAD /foo HTTP/1.1\r\nHost: localhost:2003\r\nContent-Length: 1\r\nContent-Length: 2\r\n\r\n");
	}

	/**
	 * Sends the bytes without closing the output, so a server that waits for more input times out the read.
	 */
	private static String sendRaw(String request) throws IOException {
		try (final var socket = new Socket("localhost", 2003)) {
			socket.setSoTimeout(3000);
			socket.getOutputStream().write(request.getBytes(ISO_8859_1));
			socket.getOutputStream().flush();
			return new String(socket.getInputStream().readAllBytes(), US_ASCII);
		}
	}

	/**
	 * Reads up to and including the empty line that ends the header section, without waiting for the server to close
	 * the connection.
	 */
	private static String readHeaderSection(InputStream in) throws IOException {
		final var header = new ByteArrayOutputStream();
		while (!header.toString(US_ASCII).endsWith("\r\n\r\n")) {
			final var b = in.read();
			if (b == -1)
				break;
			header.write(b);
		}
		return header.toString(US_ASCII);
	}

	@Test
	public void testTimeoutDefault() throws Exception {
		HttpClient client = createHttpClient(1000);

		sp1.getFlow().addFirst(new AbstractInterceptor() {
			@Override
			public Outcome handleResponse(Exchange exc) {
				exc.getResponse().getHeader().add(KEEP_ALIVE, "max=2");
				return CONTINUE;
			}
		});

		assertEquals(200, issueRequest(client));
		assertEquals(1, hashs.size());

		sleep(1500);

		assertEquals(200, issueRequest(client));
		assertEquals(2, hashs.size());
	}

	@Test
	void connectionClose() throws Exception {
		HttpClient client = createHttpClient(500);

		sp1.getFlow().addFirst(new AbstractInterceptor() {
			@Override
			public Outcome handleResponse(Exchange exc) {
				exc.getResponse().getHeader().add(KEEP_ALIVE, "max=2");
				return CONTINUE;
			}
		});

		assertEquals(200, issueRequest(client)); // opens connection 1
		assertEquals(1, hashs.size());

		sleep(200);

		assertEquals(1, client.getConnectionFactory().getConnectionManager().getNumberInPool());
		sleep(600); // connection closer did not yet run (runs at 2*keep_alive_timeout)
		// connection 1 is now dead, but still in pool
		assertEquals(1, client.getConnectionFactory().getConnectionManager().getNumberInPool());

		assertEquals(200, issueRequest(client)); // opens connection 2
		assertEquals(2, hashs.size());

		sleep(600); // connection closer runs and closes both
		assertEquals(0, client.getConnectionFactory().getConnectionManager().getNumberInPool());
	}

	@Test
	void timeoutCustom() throws Exception {
		HttpClient client = createHttpClient(1000);

		sp1.getFlow().addFirst(new AbstractInterceptor() {
			@Override
			public Outcome handleResponse(Exchange exc) {
				exc.getResponse().getHeader().add(KEEP_ALIVE, "timeout=1,max=2");
				return CONTINUE;
			}
		});

		assertEquals(200, issueRequest(client));
		assertEquals(1, hashs.size());

		sleep(1500);

		assertEquals(200, issueRequest(client));
		assertEquals(2, hashs.size());

		assertEquals(200, issueRequest(client));
		assertEquals(2, hashs.size());

		assertEquals(200, issueRequest(client));
		assertEquals(3, hashs.size());
	}

	@Test
	public void testMaxParameter() throws Exception {
		HttpClient client = new HttpClient();

		sp1.getFlow().addFirst(new AbstractInterceptor() {
			@Override
			public Outcome handleResponse(Exchange exc) {
				exc.getResponse().getHeader().add(KEEP_ALIVE, "max=2");
				return CONTINUE;
			}
		});

		assertEquals(200, issueRequest(client));
		assertEquals(200, issueRequest(client));
		assertEquals(1, hashs.size());

		assertEquals(200, issueRequest(client));
		assertEquals(2, hashs.size());

		assertEquals(200, issueRequest(client));
		assertEquals(2, hashs.size());

		assertEquals(200, issueRequest(client));
		assertEquals(3, hashs.size());
	}

}
