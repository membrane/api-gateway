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

package com.predic8.membrane.servlet.embedded;

import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.http.*;
import com.predic8.membrane.core.transport.Transport;
import com.predic8.membrane.core.transport.http.AbortException;
import com.predic8.membrane.core.transport.http.AbstractHttpHandler;
import com.predic8.membrane.core.transport.http.EOFWhileReadingFirstLineException;
import com.predic8.membrane.core.util.DNSCache;
import com.predic8.membrane.core.util.EndOfStreamException;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.util.Enumeration;

import static com.predic8.membrane.core.exchange.Exchange.HTTP_SERVLET_REQUEST;
import static com.predic8.membrane.core.http.Header.TRANSFER_ENCODING;

class HttpServletHandler extends AbstractHttpHandler {
	private static final Logger log = LoggerFactory.getLogger(HttpServletHandler.class);

	private final HttpServletRequest request;
	private final HttpServletResponse response;
	private final InetAddress remoteAddr, localAddr;

	public HttpServletHandler(HttpServletRequest request, HttpServletResponse response,
			Transport transport) throws IOException {
		super(transport);
		this.request = request;
		this.response = response;
		remoteAddr = InetAddress.getByName(request.getRemoteAddr());
		localAddr = InetAddress.getByName(request.getLocalAddr());
		exchange = new Exchange(this);

		exchange.setProperty(HTTP_SERVLET_REQUEST, request);
	}

	public void run() {
		try {
			srcReq = createRequest();

			exchange.received();

			try {
				DNSCache dnsCache = getTransport().getRouter().getDnsCache();
				String ip = dnsCache.getHostAddress(remoteAddr);
				exchange.setRemoteAddrIp(ip);
				exchange.setRemoteAddr(getTransport().isReverseDNS() ? dnsCache.getHostName(remoteAddr) : ip);

				exchange.setRequest(srcReq);
				exchange.setOriginalRequestUri(srcReq.getUri());

				invokeHandlers();
			} catch (AbortException e) {
				exchange.finishExchange(true, exchange.getErrorMessage());
				writeResponse(exchange.getResponse());
				return;
			}

			exchange.getRequest().readBody(); // read if not already read
			writeResponse(exchange.getResponse());
			exchange.setCompleted();
		} catch (EndOfStreamException e) {
			log.debug("stream closed");
		} catch (EOFWhileReadingFirstLineException e) {
			log.debug("Client connection terminated before line was read. Line so far: ("
					+ e.getLineSoFar() + ")");
		} catch (ReadingBodyException e) {
			logReadingBodyException(e);
		} catch (WritingBodyException e) {
			logWritingBodyException(e);
		} catch (Exception e) {
			log.error(e.getMessage(), e);
		} finally {
			exchange.detach();
		}

	}

	protected void writeResponse(Response res) throws Exception {
		response.setStatus(res.getStatusCode());
		// The backend's options are for its own connection; the servlet container manages the client's.
		res.getHeader().replaceConnection();
		for (HeaderField header : res.getHeader().getAllHeaderFields()) {
			if (header.getHeaderName().hasName(TRANSFER_ENCODING))
				continue;
			response.addHeader(header.getHeaderName().toString(), header.getValue());
		}

		ServletOutputStream out = response.getOutputStream();
		res.getBody().write(new PlainBodyTransferer(out), false);
		out.flush();

		response.flushBuffer();

		exchange.setTimeResSent(System.currentTimeMillis());
		exchange.collectStatistics();
	}

	private Request createRequest() throws IOException {
		return createRequest(
				request.getMethod(),
				getRequestTarget(request.getRequestURI(), request.getQueryString(), request.getContextPath(), getTransport().isRemoveContextRoot()),
				request.getProtocol(),
				createHeader(),
				request.getInputStream());
	}

	/**
	 * Builds the request target, without the context path if it is removed. A container that does not redirect the
	 * bare context root "/ctx" to "/ctx/" passes it on, which leaves no path, so the target becomes "/" or "/?q".
	 */
	static String getRequestTarget(String requestURI, String queryString, String contextPath, boolean removeContextRoot) {
		String pathQuery = requestURI;
		if (queryString != null)
			pathQuery += "?" + queryString;

		if (removeContextRoot && !contextPath.isEmpty() && pathQuery.startsWith(contextPath)) {
			pathQuery = pathQuery.substring(contextPath.length());
			if (!pathQuery.startsWith("/"))
				pathQuery = "/" + pathQuery;
		}
		return pathQuery;
	}

	public Request createRequest(String method, String uri, String protocol, Header header, InputStream in) {
		if (!protocol.startsWith("HTTP/"))
			throw new RuntimeException("Unknown protocol '" + protocol + "'");

		return new Request.Builder()
				.method(method)
				.uri(uri)
				.header(header)
				.body(in)
				.version(protocol.substring(5))
				.build();
	}

	private Header createHeader() {
		Header header = new Header();
		Enumeration<?> e = request.getHeaderNames();
		while (e.hasMoreElements()) {
			String key = (String)e.nextElement();
			Enumeration<?> e2 = request.getHeaders(key);
			while (e2.hasMoreElements()) {
				String value = (String)e2.nextElement();
				header.add(key, value);
			}
		}
		header.removeFieldsNamedInConnection();
		// The client's options are for its connection to the servlet container. Connection is replaced when the
		// request is sent on.
		header.removeHopByHopFieldsExcept(Header.CONNECTION);
		return header;
	}

	@Override
	public void shutdownInput() throws IOException {
		request.getInputStream().close();
		// nothing more we can do, since the servlet API does not give
		// us access to the TCP API
	}

	@Override
	public InetAddress getLocalAddress() {
		return localAddr;
	}

	@Override
	public int getLocalPort() {
		return request.getLocalPort();
	}

	@Override
	public ServletTransport getTransport() {
		return (ServletTransport)super.getTransport();
	}

	@Override
	public boolean isMatchLocalPort() {
		return false;
	}

	@Override
	public String getContextPath(Exchange exc) {
		if (!getTransport().isRemoveContextRoot())
			return "";
		return exc.getProperty(Exchange.HTTP_SERVLET_REQUEST, HttpServletRequest.class).getContextPath();
	}

}
