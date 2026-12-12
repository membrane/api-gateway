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
package com.predic8.membrane.core.transport.http;

import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.http.*;
import com.predic8.membrane.core.transport.http.client.ProxyConfiguration;
import com.predic8.membrane.core.transport.ssl.SSLProvider;
import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.annotation.Nullable;
import javax.net.ssl.SSLSocket;
import java.io.*;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.Objects;

import static com.predic8.membrane.annot.Constants.USERAGENT;
import static com.predic8.membrane.core.transport.http.ByteStreamLogging.*;
import static com.predic8.membrane.core.util.text.TextUtil.isNullOrEmpty;
import static java.nio.charset.StandardCharsets.US_ASCII;

/**
 * A {@link Connection} is an outbound TCP/IP (with or without TLS) connection, possibly managed
 * by a {@link ConnectionManager}.
 * <p>
 * It is symbiotic to an {@link Exchange} during the exchange's HTTP client
 * call, which starts in {@link HttpClient#call(Exchange)} and ends when the
 * HTTP response body has fully been read (or never, if
 * {@link Request#isBindTargetConnectionToIncoming()} is true).
 * <p>
 * During this period of time, first the {@link Exchange} (and the current thread) owns the connection (=is responsible
 * for reading the body and then closing). When the {@link Exchange} comes back to {@link HttpServerHandler} and still owns
 * the Connection, {@link HttpServerHandler} transfers the ownership of the Connection to the next {@link Exchange} or simply
 * discards the body and closes the Connection.
 * <p>
 * The connection will be registered by the {@link HttpClient} as a
 * {@link MessageObserver} on the {@link Response} to get notified when the HTTP
 * response body has fully been read and it should deassociate itself from the
 * exchange.
 * <p>
 * See {@link ByteStreamLogging} on how to enable traffic logging.
 */
public class Connection implements Closeable, MessageObserver, NonRelevantBodyObserver {

	private static final Logger log = LoggerFactory.getLogger(Connection.class.getName());
	public static final String MEMBRANE_HTTPCLIENT_BUFFER_SIZE = "membrane.httpclient.buffer.size";
	private static final int BUFFER_SIZE = getDefaultBufferSize();

	public final ConnectionManager mgr;
	public final String host;
	private final int port; // the target port, which differs from socket.getPort() if a proxy is used
	private final SSLProvider sslProvider;
    private final String sniServerName;
	private final ProxyConfiguration proxyConfiguration;
	private final SSLProvider proxySSLProvider;
    public Socket socket;
	public InputStream in;
	public OutputStream out;

	private long lastUse;
	private long timeout;
	private int maxExchanges = Integer.MAX_VALUE;
	private int completedExchanges;

	private Exchange exchange;
	private boolean keepAttachedToExchange;

	/**
	 * Whether this connection may carry another request once the body of the current response is complete, see
	 * {@link #setReusable(boolean)}.
	 */
	private boolean reusable;

	/**
	 * Whether this connection is closed once the body of the current response is complete, see
	 * {@link #closeAfterResponse()}.
	 */
	private boolean closingAfterResponse;

	/**
	 * If the connection is tunneled through a proxy and the connection to the real backend uses TLS
	 */
	private boolean tunneled;

	public static Connection open(String host, int port, String localHost, SSLProvider sslProvider, int connectTimeout) throws IOException {
		return open(host, port, localHost, sslProvider, null, connectTimeout);
	}

	public static Connection open(String host, int port, String localHost, SSLProvider sslProvider, ConnectionManager mgr,
								  int connectTimeout, @Nullable String sniServername, @Nullable ProxyConfiguration proxy,
								  @Nullable SSLProvider proxySSLProvider, @Nullable String[] applicationProtocols) throws IOException {
		Connection con = new Connection(mgr, host, port, sslProvider, sniServername, proxy, proxySSLProvider);

		String origHost = host;
		int origPort = port;
		SSLProvider origSSLProvider = sslProvider;
		String origSniServername = sniServername;
		if (proxy != null) {
			sslProvider = proxySSLProvider;
			host = proxy.getHost();
			port = proxy.getPort();
			sniServername = null;
		}

		// Everything up to here happens before the first byte of the request is written, so a timeout
		// in this block means nothing was sent. ConnectTimeoutException carries that fact to the
		// retry handling, which the JDK's undifferentiated SocketTimeoutException cannot.
		try {
			if (sslProvider != null) {
				if (isNullOrEmpty(localHost))
					con.socket = sslProvider.createSocket(host, port, connectTimeout, sniServername, applicationProtocols);
				else
					con.socket = sslProvider.createSocket(host, port, InetAddress.getByName(localHost), 0,
							connectTimeout, sniServername, applicationProtocols);
			} else {
				if (isNullOrEmpty(localHost)) {
					con.socket = new Socket();
				} else {
					con.socket = new Socket();
					con.socket.bind(new InetSocketAddress(InetAddress.getByName(localHost), 0));
				}
				con.socket.connect(new InetSocketAddress(host, port), connectTimeout);
			}

			if (proxy != null && origSSLProvider != null) {
				con.doTunnelHandshake(proxy, con.socket, origHost, origPort);
				con.socket = origSSLProvider.createSocket(con.socket, origHost, origPort, connectTimeout, origSniServername, applicationProtocols);
			}
		} catch (SocketTimeoutException e) {
			// The socket can already be open here: a timeout during the proxy handshake or the TLS
			// wrapping happens after it was connected. Without closing it the descriptor leaks, and a
			// retried connect attempt would leak one more.
			ConnectTimeoutException timedOut = new ConnectTimeoutException(
					"Connecting to %s:%d timed out after %dms.".formatted(host, port, connectTimeout), e);
			closeSocket(con.socket, timedOut);
			throw timedOut;
		}

		log.debug("Opened connection on localPort: {}", con.socket.getLocalPort());

		con.setupStreams();
		return con;
	}

	/**
	 * Closes a socket that is being abandoned because opening the connection failed. A failure to close
	 * is attached to the original exception rather than replacing it.
	 */
	private static void closeSocket(@Nullable Socket socket, Exception cause) {
		if (socket == null)
			return;
		try {
			socket.close();
		} catch (IOException closeFailure) {
			cause.addSuppressed(closeFailure);
		}
	}

	private void setupStreams() throws IOException {
		if (ByteStreamLogging.isLoggingEnabled()) {
			int id = newConnectionId();
			out = new BufferedOutputStream(wrapConnectionOutputStream(socket.getOutputStream(), "membrane=>backend " + id), BUFFER_SIZE);
            in = new BufferedInputStream(wrapConnectionInputStream(socket.getInputStream(), "backend=>membrane " + id), BUFFER_SIZE);
		} else {
			out = new BufferedOutputStream(socket.getOutputStream(), BUFFER_SIZE);
			in = new BufferedInputStream(socket.getInputStream(), BUFFER_SIZE);
		}
	}

	private static int getDefaultBufferSize() {
		if (System.getProperty(MEMBRANE_HTTPCLIENT_BUFFER_SIZE) != null)
			return Integer.parseInt(System.getProperty(MEMBRANE_HTTPCLIENT_BUFFER_SIZE));
		return 2048;
	}

	public static Connection open(String host, int port, String localHost, SSLProvider sslProvider, ConnectionManager mgr, int connectTimeout) throws IOException {
		return open(host, port, localHost, sslProvider, mgr, connectTimeout, null, null, null, null);
	}

	private Connection(ConnectionManager mgr, String host, int port, @Nullable SSLProvider sslProvider, @Nullable String sniServerName, @Nullable ProxyConfiguration proxy, SSLProvider proxySSLProvider) {
		this.mgr = mgr;
		this.host = host;
		this.port = port;
		this.sslProvider = sslProvider;
        this.sniServerName = sniServerName;
		this.proxyConfiguration = proxy;
		this.proxySSLProvider = proxySSLProvider;
    }

    /**
     * Checks whether a request with these parameters may use this connection. The parameters are those that
     * {@link ConnectionManager} pools connections by.
     *
     * A plain HTTP connection to a proxy matches every target, as the pool hands it out for any target.
     *
     * A connection bound to an inbound connection can be offered to another HttpClient or to an exchange with
     * another SSL context, so none of the parameters can be taken for granted.
     *
     * @param sslProvider the TLS configuration the request to the target needs, or null for plain HTTP
     * @param sniServerName the server name the request sends in the TLS handshake, or null
     * @param proxy the proxy the request has to go through, or null
     */
    public boolean isSame(String host, int port, @Nullable SSLProvider sslProvider, @Nullable String sniServerName,
                          @Nullable ProxyConfiguration proxy) {
        if (socket == null || !Objects.equals(sslProvider, this.sslProvider) || !Objects.equals(proxy, proxyConfiguration))
            return false;
        if (sslProvider == null)
            return proxyConfiguration != null || host.equals(this.host) && port == this.port; // see ConnectionManager.createKey
        return host.equals(this.host) && port == this.port && Objects.equals(sniServerName, this.sniServerName);
    }

	/** Closes the socket without flushing buffered output, unblocking outstanding I/O. */
	public void abort() throws IOException {
		if (socket == null)
			return;
		try {
			socket.close();
			socket = null;
		} finally {
			if (mgr != null)
				mgr.releaseConnection(this);
		}
	}

	public void close() throws IOException {
		if (socket == null)
			return;

		log.debug("Closing HTTP connection LocalPort: {}", socket.getLocalPort());

		try {
			if (in != null)
				in.close();

			if (out != null) {
				try {
					out.flush();
					out.close();
				} catch (IOException ignored) {}
			}

			// Test for isClosed() is needed!
			if (!(socket instanceof SSLSocket) && !socket.isClosed())
				socket.shutdownInput();

		} finally {
			// Close and forget the socket even if a step above failed: releaseConnection() must see this
			// connection as closed, or it would pool it or, with the manager shut down, close it again.
			try {
				socket.close();
			} finally {
				socket = null;
				if (mgr != null)
					mgr.releaseConnection(this); // this.isClosed() == true, but mgr keeps track of number of connections
			}
		}
	}

	@Override
	protected void finalize() throws Throwable {
		close();
	}

	public boolean isClosed() {
		return socket == null || socket.isClosed();
	}

	/**
	 * See {@link ConnectionManager} for documentation.
	 */
	public void release() throws IOException {
		if (mgr != null)
			mgr.releaseConnection(this);
		else
			close();
	}

	@Override
	public void bodyChunk(Chunk chunk) {
		// do nothing
	}

	@Override
	public void bodyChunk(byte[] buffer, int offset, int length) {
		// do nothing
	}

	@Override
	public void bodyRequested(AbstractBody body) {
		// do nothing
	}

	/**
	 * A failed body read leaves this connection desynchronized: the rest of the body is still in the
	 * stream and would be parsed as the beginning of the next message. Close it rather than letting it
	 * go back into the pool.
	 * <p>
	 * {@link HttpServerHandler} closes an orphaned target connection as well, but only for exchanges
	 * that reach its {@code finally}; connections obtained directly via {@link ConnectionFactory} have
	 * no such backstop.
	 */
	@Override
	public void bodyFailed(ReadingBodyException e) {
		if (exchange == null)
			return;
		// detach before closing: a failing close() must not leave this connection attached to the exchange
		exchange.setTargetConnection(null);
		exchange = null;
		try {
			close();
		} catch (IOException e2) {
			throw new RuntimeException(e2);
		}
	}

	@Override
	public void bodyComplete(AbstractBody body) {
		lastUse = System.currentTimeMillis();
		completedExchanges++;

		try {
			if (exchange != null) {
				if (closingAfterResponse || !reusable) {
					exchange.setTargetConnection(null);
					exchange = null;
					close();
					return;
				}
				if (keepAttachedToExchange)
					return;
				exchange.setTargetConnection(null);
				exchange = null;
				release(); // here the current thread loses ownership of the Connection
			}
		} catch (IOException e) {
			throw new RuntimeException(e);
		}

	}

	public final void setTimeout(long timeout) {
		this.timeout = timeout;
	}

	public final long getTimeout() {
		return timeout;
	}

	public final int getMaxExchanges() {
		return maxExchanges;
	}

	public final void setMaxExchanges(int maxExchanges) {
		this.maxExchanges = maxExchanges;
	}

	public final int getCompletedExchanges() {
		return completedExchanges;
	}

	public final long getLastUse() {
		return lastUse;
	}

	public String getHost() {
		return host;
	}

	public int getPort() {
		return port;
	}

	void setKeepAttachedToExchange(boolean keepAttachedToExchange) {
		this.keepAttachedToExchange = keepAttachedToExchange;
	}

	public void setExchange(Exchange exchange) {
		this.exchange = exchange;
	}

	/**
	 * Sets whether this connection may carry another request once the body of the current response is complete. It
	 * is decided when the response arrives: by the time the body is complete, the fields that told may have been
	 * replaced with the options for the client connection.
	 */
	public void setReusable(boolean reusable) {
		this.reusable = reusable;
	}

	/**
	 * Closes this connection once the body of the current response is complete, instead of handing it back for another
	 * request, also when it is bound to the exchange.
	 */
	public void closeAfterResponse() {
		closingAfterResponse = true;
	}

	@Override
	public String toString() {
		if (socket == null) {
			return "null";
		}
		if (socket.getRemoteSocketAddress() != null) {
			return socket.getRemoteSocketAddress().toString();
		}
		return "Not connected to remote!";
	}

    public String getSniServerName() {
        return sniServerName;
    }

	public ProxyConfiguration getProxyConfiguration() {
		return proxyConfiguration;
	}

	public SSLProvider getProxySSLProvider() {
		return proxySSLProvider;
	}

	// From https://docs.oracle.com/javase/7/docs/technotes/guides/security/jsse/samples/sockets/client/SSLSocketClientWithTunneling.java
	/*
	 *
	 * Copyright (c) 1994, 2004, Oracle and/or its affiliates. All rights reserved.
	 *
	 * Redistribution and use in source and binary forms, with or
	 * without modification, are permitted provided that the following
	 * conditions are met:
	 *
	 * -Redistribution of source code must retain the above copyright
	 * notice, this list of conditions and the following disclaimer.
	 *
	 * Redistribution in binary form must reproduce the above copyright
	 * notice, this list of conditions and the following disclaimer in
	 * the documentation and/or other materials provided with the
	 * distribution.
	 *
	 * Neither the name of Oracle nor the names of
	 * contributors may be used to endorse or promote products derived
	 * from this software without specific prior written permission.
	 *
	 * This software is provided "AS IS," without a warranty of any
	 * kind. ALL EXPRESS OR IMPLIED CONDITIONS, REPRESENTATIONS AND
	 * WARRANTIES, INCLUDING ANY IMPLIED WARRANTY OF MERCHANTABILITY,
	 * FITNESS FOR A PARTICULAR PURPOSE OR NON-INFRINGEMENT, ARE HEREBY
	 * EXCLUDED. SUN MICROSYSTEMS, INC. ("SUN") AND ITS LICENSORS SHALL
	 * NOT BE LIABLE FOR ANY DAMAGES SUFFERED BY LICENSEE AS A RESULT
	 * OF USING, MODIFYING OR DISTRIBUTING THIS SOFTWARE OR ITS
	 * DERIVATIVES. IN NO EVENT WILL SUN OR ITS LICENSORS BE LIABLE FOR
	 * ANY LOST REVENUE, PROFIT OR DATA, OR FOR DIRECT, INDIRECT,
	 * SPECIAL, CONSEQUENTIAL, INCIDENTAL OR PUNITIVE DAMAGES, HOWEVER
	 * CAUSED AND REGARDLESS OF THE THEORY OF LIABILITY, ARISING OUT OF
	 * THE USE OF OR INABILITY TO USE THIS SOFTWARE, EVEN IF SUN HAS
	 * BEEN ADVISED OF THE POSSIBILITY OF SUCH DAMAGES.
	 *
	 * You acknowledge that this software is not designed, licensed or
	 * intended for use in the design, construction, operation or
	 * maintenance of any nuclear facility.
	 */
	/*
   * Tell our tunnel where we want to CONNECT, and look for the
   * right reply.  Throw IOException if anything goes wrong.
   */
	private void doTunnelHandshake(ProxyConfiguration proxy, Socket tunnel, String host, int port)
			throws IOException {
		if (log.isDebugEnabled())
			log.debug("send 'CONNECT {}:{}' to {}", host, port, getHostString(proxy));
		OutputStream out = tunnel.getOutputStream();
		out.write(createConnectMessage(proxy, host, port));
		out.flush();

      /*
       * We need to store the reply so we can create a detailed
       * error message to the user.
       */
		byte[] 			reply = new byte[1024];
		int             replyLen = 0;
		int             newlinesSeen = 0;
		boolean         headerDone = false;     /* Done on first newline */

		InputStream     in = tunnel.getInputStream();

		while (newlinesSeen < 2) {
			int i = in.read();
			if (i < 0) {
				throw new IOException("Unexpected EOF from proxy");
			}
			if (i == '\n') {
				headerDone = true;
				++newlinesSeen;
			} else if (i != '\r') {
				newlinesSeen = 0;
				if (!headerDone && replyLen < reply.length) {
					reply[replyLen++] = (byte) i;
				}
			}
		}

      /*
       * Converting the byte array to a string is slightly wasteful
       * in the case where the connection was successful, but it's
       * insignificant compared to the network overhead.
       */
		String replyStr = new String(reply, 0, replyLen, US_ASCII);

        /* Look for '200 OK' response. Probably, some proxies may return HTTP/1.1 back */
		if (!replyStr.startsWith("HTTP/1.0 200") && !replyStr.startsWith("HTTP/1.1 200")) {
			throw new UnableToTunnelException("Unable to tunnel through %s:%d. Proxy returns '%s'".formatted(proxy.getHost(), proxy.getPort(), replyStr));
		}

      	/* tunneling Handshake was successful! */
		tunneled = true;
	}

	private static @NotNull String getHostString(ProxyConfiguration proxy) {
		return proxy.getHost() + ((proxy.isAuthentication()) ? " authenticated" : "");
	}

	private static byte @NotNull [] createConnectMessage(ProxyConfiguration proxy, String host, int port) {
		var msg = "CONNECT %s:%d HTTP/1.0\r\nUser-Agent: %s\r\n%s\r\n"
				.formatted(host, port, USERAGENT, getProxyAuthenticationHeader(proxy));
		// We really do want ASCII -- the http protocol doesn't change with locale.
		return msg.getBytes(US_ASCII);
	}

	private static @NotNull String getProxyAuthenticationHeader(ProxyConfiguration proxy) {
		return proxy.isAuthentication() ? ("Proxy-Authorization: %s\r\n".formatted(proxy.getCredentials())) : "";
	}

	public SSLProvider getSslProvider() {
		return sslProvider;
	}

	/**
	 * @return true If the connection is tunneled through a proxy and the connection to the real backend uses TLS
	 */
	public boolean isTunneled() {
		return tunneled;
	}
}
