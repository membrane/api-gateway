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

package com.predic8.membrane.core.transport.http;

import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.http.*;
import com.predic8.membrane.core.transport.http2.Http2ServerHandler;
import com.predic8.membrane.core.transport.http2.Http2TlsSupport;
import com.predic8.membrane.core.transport.ssl.SSLProvider;
import com.predic8.membrane.core.transport.ssl.TLSUnrecognizedNameException;
import com.predic8.membrane.core.util.DNSCache;
import com.predic8.membrane.core.util.EndOfStreamException;
import com.predic8.membrane.core.util.Util;
import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.net.ssl.SSLException;
import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.SSLSocket;
import java.io.*;
import java.net.InetAddress;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

import static com.predic8.membrane.core.exceptions.ProblemDetails.user;
import static com.predic8.membrane.core.http.Header.*;
import static com.predic8.membrane.core.http.Response.notImplemented;
import static com.predic8.membrane.core.transport.http.ByteStreamLogging.*;
import static com.predic8.membrane.core.transport.http.HttpServerHandler.RequestProcessingResult.*;
import static com.predic8.membrane.core.transport.http.HttpServerThreadFactory.DEFAULT_THREAD_NAME;
import static com.predic8.membrane.core.util.HttpUtil.MAX_LINE_LENGTH;
import static com.predic8.membrane.core.util.StompUtil.isSTOMPConnectFrame;
import static com.predic8.membrane.core.util.StompUtil.isTunneledWithoutResponse;
import static com.predic8.membrane.core.util.text.StringUtil.maskNonPrintableCharacters;
import static com.predic8.membrane.core.util.text.StringUtil.truncateAfter;
import static com.predic8.membrane.core.util.text.TextUtil.escapeControlCharsForLog;
import static java.lang.Thread.currentThread;
import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static java.util.concurrent.TimeUnit.NANOSECONDS;

public class HttpServerHandler extends AbstractHttpHandler implements Runnable, TwoWayStreaming {

    private static final Logger log = LoggerFactory.getLogger(HttpServerHandler.class);

    private static final int BUFFER_SIZE = 2048;

    /**
     * How long the server reads and discards input before it closes a connection, see
     * {@link #halfCloseAndDrainInput()}. Kept short, because a server thread is held meanwhile.
     */
    static final int DRAIN_TIME_LIMIT_MILLIS = 2_000;

    /**
     * How many bytes of input the server reads and discards at most before it closes a connection, see
     * {@link #halfCloseAndDrainInput()}.
     */
    static final int DRAIN_BYTE_LIMIT = 1024 * 1024;

    private static final AtomicInteger counter = new AtomicInteger();

    private final HttpEndpointListener endpointListener;
    private final Socket rawSourceSocket;
    private Socket sourceSocket;
    private InputStream srcIn;
    private OutputStream srcOut;

    /**
     * The body of the current request as read from the client connection. The flow may replace the request or its
     * body, but only this body tells whether the connection is at the start of the next request.
     */
    private AbstractBody clientBody;

    /**
     * Whether the client sent the current request as HEAD. The flow may change the method, e.g. to POST for a SOAP
     * backend, but the client still ends the response after its header fields.
     */
    private boolean headRequest;

    /**
     * Whether the client's request allows the connection to stay open, read when it arrived: the request is sent on
     * with Membrane's own options for the backend connection instead of the client's.
     */
    private boolean clientKeepAlive;

    // The client may still be waiting even when Connection names Expect and removes it from the request.
    private boolean clientAwaitingContinue;

    /**
     * Whether the client may still be sending the request when the connection is closed, because the response was
     * sent before the request was read to its end. The input is then drained before the close, see
     * {@link #halfCloseAndDrainInput()}.
     */
    private boolean drainInputBeforeClose;

    private boolean showSSLExceptions = false;
    private Http2ServerHandler http2ServerHandler;


    public HttpServerHandler(Socket socket, HttpEndpointListener endpointListener) {
        super(endpointListener.getTransport());
        this.endpointListener = endpointListener;
        this.sourceSocket = socket;
        this.rawSourceSocket = socket;
    }

    @Override
    public HttpTransport getTransport() {
        return (HttpTransport) super.getTransport();
    }

    private void setup() throws IOException, EndOfStreamException {
        this.exchange = new Exchange(this);
        SSLProvider sslProvider = endpointListener.getSslProvider();
        if (sslProvider != null) {
            showSSLExceptions = sslProvider.showSSLExceptions();
            sourceSocket = sslProvider.wrapAcceptedSocket(sourceSocket);
        }
        log.debug("New ServerThread created. {}", counter.incrementAndGet());
        setupInAndOut();
        sourceSocket.setSoTimeout(endpointListener.getTransport().getSocketTimeout());
        sourceSocket.setTcpNoDelay(endpointListener.getTransport().isTcpNoDelay());
    }

    /**
     * Runs the TLS handshake before the first read. Done implicitly by that read, a failure would surface as
     * whatever the JDK throws there, e.g. a SocketException when the client rejects the certificate, and could not
     * be told apart from a client closing an established connection. Like that read, the handshake counts as idle,
     * so a reload can close the connection.
     *
     * @return false if the handshake failed, which has been logged then
     */
    private boolean completeTlsHandshake() throws IOException {
        if (!(sourceSocket instanceof SSLSocket sslSocket))
            return true;
        endpointListener.setIdleStatus(sourceSocket, true);
        try {
            sslSocket.startHandshake();
            return true;
        } catch (SocketTimeoutException e) {
            throw e;
        } catch (IOException e) {
            if (endpointListener.isClosed()) // the connection was closed by a reload or shutdown, not by the client
                throw e;
            logFailedTlsHandshake(e);
            return false;
        } finally {
            endpointListener.setIdleStatus(sourceSocket, false);
        }
    }

    private void logFailedTlsHandshake(IOException e) {
        log.info("TLS handshake with client failed: {}", escapeControlCharsForLog(e.getMessage()));
        if (showSSLExceptions)
            log.info("", e);
    }

    private void setupInAndOut() throws IOException {
        if (ByteStreamLogging.isLoggingEnabled()) {
            int id = newConnectionId();
            srcIn = new BufferedInputStream(wrapConnectionInputStream(sourceSocket.getInputStream(), "client=>membrane " + id), BUFFER_SIZE);
            srcOut = new BufferedOutputStream(wrapConnectionOutputStream(sourceSocket.getOutputStream(), "membrane=>client " + id), BUFFER_SIZE);
            return;
        }
        srcIn = new BufferedInputStream(sourceSocket.getInputStream(), BUFFER_SIZE);
        srcOut = new BufferedOutputStream(sourceSocket.getOutputStream(), BUFFER_SIZE);
    }

    public void run() {
        Connection boundConnection = null; // see Request.isBindTargetConnectionToIncoming()
        try {
            updateThreadName(true);
            setup();
            if (!completeTlsHandshake())
                return;
            while (true) {
                var result = processSingleRequest(boundConnection);

                boundConnection = result.boundConnection;

                if (result.shouldTerminate()) {
                    break;
                }
            }
        } catch (SocketTimeoutException e) {
            log.debug("Socket of thread {} timed out", counter);
        } catch (SocketException se) {
            log.debug("client socket closed");
        } catch (TLSUnrecognizedNameException e) {
            if (showSSLExceptions)
                log.info("{}", e.getMessage());
        } catch (SSLHandshakeException e) {
            logFailedTlsHandshake(e);
        } catch (SSLException s) {
            if (showSSLExceptions) {
                if (s.getCause() instanceof SocketException) {
                    log.debug("SSL socket closed");
                } else {
                    log.error("", s);
                }
            }
        } catch (EndOfStreamException e) {
            log.debug("stream closed");
        } catch (NoMoreRequestsException e) {
            // happens at the end of a keep-alive connection
        } catch (NoResponseException e) {
            log.debug("No response received. Maybe increase the keep-alive timeout on the server.");
        } catch (EOFWhileReadingFirstLineException e) {
            log.debug("Client connection terminated before first line was read. Line so far: {}", getLineMaskedAndTruncated(e.getLineSoFar()));
        } catch (EOFWhileReadingLineException e) {
            log.debug("Client connection terminated while reading header line: {}", getLineMaskedAndTruncated(e.getLineSoFar()));
        } catch (RequestLineTooLongException e) {
            // RFC 9112 §3
            log.debug("Rejecting request with a too long request line: {}", getLineMaskedAndTruncated(e.getLine()));
            respondAndClose(414, "URI Too Long", "uri-too-long", lineTooLongDetail());
        } catch (TooManyHeaderFieldsException e) {
            // RFC 6585 §5, logged by Header
            respondAndClose(431, "Request Header Fields Too Large", "header-fields-too-large", e.getMessage());
        } catch (LineTooLongException e) {
            // RFC 6585 §5
            log.debug("Rejecting request with a too long header line: {}", getLineMaskedAndTruncated(e.getLine()));
            respondAndClose(431, "Request Header Fields Too Large", "header-fields-too-large", lineTooLongDetail());
        } catch (UnsupportedTransferCodingException e) {
            // RFC 9112 §6.1: a transfer coding the server does not understand SHOULD be answered with 501.
            log.debug("Rejecting request with unsupported transfer coding: {}", e.getMessage());
            respondAndClose(501, "Not Implemented", "unsupported-transfer-coding", e.getMessage());
        } catch (UnsupportedHttpVersionException e) {
            // RFC 9110 §15.6.6
            log.debug("Rejecting request with unsupported HTTP version.");
            respondAndClose(505, "HTTP Version Not Supported", "unsupported-http-version", e.getMessage());
        } catch (InvalidHostException e) {
            // RFC 9112 §3.2, logged by Request.rejectInvalidHost()
            respondAndClose(400, "Bad Request", "invalid-host", e.getMessage());
        } catch (MalformedHeaderException e) {
            // Invalid message framing (e.g. conflicting Content-Length), RFC 9112 §6.3:
            // respond 400 and close the connection to avoid request smuggling.
            log.debug("Rejecting request with invalid framing: {}", e.getMessage());
            respondAndClose(400, "User error.", "invalid-framing", e.getMessage());
        } catch (ReadingBodyException e) {
            logReadingBodyException(e);
        } catch (WritingBodyException e) {
            logWritingBodyException(e);
        } catch (Exception e) {
            log.error("", e);
        } finally {
            if (boundConnection != null)
                try {
                    boundConnection.close();
                } catch (IOException e) {
                    log.debug("Closing bound connection.", e);
                }

            try {
                closeConnections();
            } finally {
                // after the close, so a connection that drains its input still counts toward the limit per client
                endpointListener.setOpenStatus(rawSourceSocket);
            }

            // the target connection is orphaned when an exception skipped determineConnectionContinuation()
            exchange.closeTargetConnection();

            exchange.detach();

            updateThreadName(false);
        }
    }

    private static @NotNull String getLineMaskedAndTruncated(String line) {
        return maskNonPrintableCharacters(truncateAfter(line, 80));
    }

    record RequestProcessingResult(boolean shouldTerminate, Connection boundConnection) {
        static RequestProcessingResult terminate() {
            return new RequestProcessingResult(true, null);
        }

        static RequestProcessingResult terminateWithConnection(Connection conn) {
            return new RequestProcessingResult(true, conn);
        }

        static RequestProcessingResult continueWithConnection(Connection conn) {
            return new RequestProcessingResult(false, conn);
        }
    }

    private RequestProcessingResult processSingleRequest(Connection con) throws IOException, EndOfStreamException {

        // Needed to mark the connection as IDLE for reloads
        if (isSrcInEndOfFileAndSetIdleStatus()) {
            return terminateWithConnection(con);
        }

        if (Http2TlsSupport.isHttp2(sourceSocket)) {
            http2ServerHandler = new Http2ServerHandler(this, sourceSocket, srcIn, srcOut, showSSLExceptions);
            http2ServerHandler.handle();
            http2ServerHandler = null;
            return terminateWithConnection(con);
        }

        return processHttp1Request(con);
    }

    private boolean isSrcInEndOfFileAndSetIdleStatus() throws IOException {
		endpointListener.setIdleStatus(sourceSocket, true);
        try {
			srcIn.mark(2);
            if (srcIn.read() != -1) {
				srcIn.reset();
                return false;
            }
            return true;
        } finally {
			endpointListener.setIdleStatus(sourceSocket, false);
        }
    }

    private @NotNull RequestProcessingResult processHttp1Request(Connection con) throws EndOfStreamException, IOException {

        // Prepare
        srcReq = new Request();
        if (con != null) {
            exchange.setTargetConnection(con);
        }

        readAndParseRequest();

        // A STOMP command is not an HTTP method, see Request.parseStartLine()
        if (!isSTOMPConnectFrame(srcReq) && !getTransport().getMethodValidator().isValid(srcReq.getMethod()))
            return rejectInvalidMethod();

        process();
        return determineConnectionContinuation();
    }

    private RequestProcessingResult rejectInvalidMethod() throws IOException {
        log.debug("Rejecting invalid method: {}", maskNonPrintableCharacters(truncateAfter(srcReq.getMethod(), 80)));
        var response = notImplemented()
                .header(CONNECTION, Header.CLOSE)
                .build();
        // Write directly: the request was not routed yet, so no proxy/statistics are available.
        response.write(srcOut, false);
        srcOut.flush();
        drainInputBeforeClose = true; // a body may follow
        return terminate();
    }

    private void readAndParseRequest() throws IOException, EndOfStreamException {
        srcReq.read(srcIn, true);
        srcReq.rejectInvalidHost();
        clientBody = srcReq.getBody();
        headRequest = srcReq.isHEADRequest();
        exchange.received();

        log.debug("Requested URI: {}", srcReq.getUri());

        final var proxyConnection = srcReq.getHeader().getSingleValues(PROXY_CONNECTION).toList();
        if (!proxyConnection.isEmpty()) {
            srcReq.getHeader().add(CONNECTION, String.join(", ", proxyConnection));
            srcReq.getHeader().removeFields(PROXY_CONNECTION);
        }
        clientAwaitingContinue = srcReq.getHeader().is100ContinueExpected();
        srcReq.removeFieldsNamedInConnection();
        clientKeepAlive = srcReq.isKeepAlive();
        removeClientHopByHopFields(srcReq.getHeader());
    }

    /**
     * The client's hop-by-hop fields describe its own connection. <code>Connection</code> stays until the request is
     * sent on, see <code>Http1ProtocolHandler</code>, and so does <code>Upgrade</code> when the client asks for one.
     */
    private static void removeClientHopByHopFields(Header header) {
        if (header.getUpgradeProtocol() != null)
            header.removeHopByHopFieldsExcept(CONNECTION, UPGRADE);
        else
            header.removeHopByHopFieldsExcept(CONNECTION);
    }

    private @NotNull RequestProcessingResult determineConnectionContinuation() {

        if (srcReq.isCONNECTRequest() || isSTOMPConnectFrame(srcReq)) {
            log.debug("stopping HTTP Server Thread after establishing an HTTP connect");
            return terminate();
        }
        Connection con = exchange.getTargetConnection();
        exchange.setTargetConnection(null);
        if (!canKeepConnectionAlive(exchange.getResponse())) {
            drainInputBeforeClose = !isClientBodyConsumed();
            return terminateWithConnection(con);
        }
        // Release the request before the connection waits for the next one, so an idle connection does not keep it.
        srcReq = null;
        clientBody = null;
        exchange.detach();
        exchange = new Exchange(this);

        return continueWithConnection(con);
    }

    private void closeConnections() {
        try {
            if (!sourceSocket.isClosed()) {
                if (drainInputBeforeClose)
                    halfCloseAndDrainInput();
                else if (!(sourceSocket instanceof SSLSocket) && !sourceSocket.isOutputShutdown())
                    sourceSocket.shutdownOutput();
                sourceSocket.close();
            }
        } catch (Exception e2) {
            if (e2.getMessage().contains("Socket closed"))
                return;
            log.error("problems closing socket on remote port: {} on remote host: {}", sourceSocket.getPort(), sourceSocket.getInetAddress(), e2);
        }
    }

    /**
     * Reads and discards what the client still sends before the connection is closed (RFC 9112 9.6). Closing a
     * socket with unread input makes the TCP stack reset the connection, and the reset can discard the response
     * before the client has read it.
     * <p>
     * Shuts down the output first, which tells the client that the response is complete, so it can close its side.
     * Over TLS, too, unlike a close without draining: the client sees the <code>close_notify</code> alert as the end
     * of a response that has neither <code>Content-Length</code> nor chunked framing, instead of waiting for the
     * drain to end.
     * <p>
     * Stops at the end of the input, after {@link #DRAIN_TIME_LIMIT_MILLIS} or after {@link #DRAIN_BYTE_LIMIT}
     * bytes. Over TLS, a read returns only once a whole TLS record has arrived, so the time limit bounds each read
     * from the socket, not the whole drain, as when the request is read. The connection counts as idle meanwhile, so
     * a reload or shutdown closes it instead of waiting.
     */
    private void halfCloseAndDrainInput() {
        try {
            sourceSocket.shutdownOutput();
            endpointListener.setIdleStatus(sourceSocket, true);
            try {
                readAndDiscardInput();
            } finally {
                endpointListener.setIdleStatus(sourceSocket, false);
            }
        } catch (IOException e) {
            // e.g. the time limit, a reset by the client, or a reload or shutdown closing the connection
            log.debug("Stopped draining the client connection: {}", e.getMessage());
        }
    }

    private void readAndDiscardInput() throws IOException {
        final var deadline = System.nanoTime() + MILLISECONDS.toNanos(DRAIN_TIME_LIMIT_MILLIS);
        final var buffer = new byte[BUFFER_SIZE];
        var drained = 0L;
        while (drained < DRAIN_BYTE_LIMIT) {
            final var remainingMillis = NANOSECONDS.toMillis(deadline - System.nanoTime());
            if (remainingMillis <= 0)
                return;
            sourceSocket.setSoTimeout((int) remainingMillis); // never 0, which would wait forever
            final var read = srcIn.read(buffer);
            if (read == -1)
                return;
            drained += read;
        }
    }

    private void process() throws IOException {
        try {

            DNSCache dnsCache = getTransport().getRouter().getDnsCache();
            InetAddress remoteAddr = sourceSocket.getInetAddress();
            String ip = dnsCache.getHostAddress(remoteAddr);
            exchange.setRemoteAddrIp(ip);
            exchange.setRemoteAddr(getRemoteAddr(dnsCache, remoteAddr, ip));

            exchange.setRequest(srcReq);
            exchange.setOriginalRequestUri(srcReq.getUri());

            if (clientAwaitingContinue)
                srcReq.addObserver(new Expect100ContinueObserver(srcReq));
            invokeHandlers();
        } catch (AbortException e) {
            log.debug("Aborted");
            exchange.finishExchange(true, e.getMessage());

            removeBodyFromBuffer();
            writeResponse(exchange.getResponse());

            log.debug("exchange set aborted");
            return;
        }

        try {
            removeBodyFromBuffer();
            if (!isTunneledWithoutResponse(exchange))
                writeResponse(exchange.getResponse());
            // Starts a tunnel set up by StreamPump.setupConnectionForwarding()
            exchange.setCompleted();
            log.debug("exchange set completed");
        } catch (Exception e) {
            exchange.finishExchange(true, e.getMessage());
            throw e;
        }
    }

    private String getRemoteAddr(DNSCache dnsCache, InetAddress remoteAddr, String ip) {
        return getTransport().isReverseDNS() ? dnsCache.getHostName(remoteAddr) : ip;
    }

    /**
     * Read the body from the client, if not already read.
     * <p>
     * If the client is still waiting for 100 Continue and the body has not already been sent by the
     * client, nothing will be done. The body stays unread, so the connection is
     * closed after the response, see {@link #isClientBodyConsumed()}.
     */
    private void removeBodyFromBuffer() throws ReadingBodyException {
        try {

            if (!clientAwaitingContinue || srcIn.available() > 0) {
                srcReq.discardBody();
            }
        } catch (IOException e) {
            throw new ReadingBodyException(e);
        }
    }

    private void updateThreadName(boolean fromConnection) {
        if (fromConnection) {
            StringBuilder sb = new StringBuilder();
            sb.append(DEFAULT_THREAD_NAME);
            sb.append(" ");
            InetAddress ia = sourceSocket.getInetAddress();
            if (ia != null)
                sb.append(ia);
            sb.append(":");
            sb.append(sourceSocket.getPort());
            currentThread().setName(sb.toString());
            return;
        }
        currentThread().setName(DEFAULT_THREAD_NAME);
    }

    private void respondAndClose(int status, String title, String subSee, String detail) {
        try {
            final var response = user(getTransport().getRouter().getConfiguration().isProduction(), "http-server-handler")
                    .status(status)
                    .title(title)
                    .addSubSee(subSee)
                    .detail(detail)
                    .build();
            response.getHeader().setConnection(Header.CLOSE);
            // srcReq, not headRequest: the method is known once the request line was parsed, before the request failed
            if (srcReq != null && srcReq.isHEADRequest())
                response.writeWithoutBody(srcOut);
            else
                response.write(srcOut, false);
            srcOut.flush();
            drainInputBeforeClose = true;
        } catch (Exception e) {
            log.debug("Could not send {} response ({}).", status, subSee, e);
        }
    }

    private static String lineTooLongDetail() {
        return "A line has %d characters or more.".formatted(MAX_LINE_LENGTH);
    }

    /**
     * Whether the client connection can carry another request after this response. Checked both before the response
     * is written, to announce the close, and afterwards, to act on it.
     */
    private boolean canKeepConnectionAlive(Response res) {
        return clientKeepAlive && exchange.canKeepConnectionAlive() && isClientBodyConsumed() && !res.isRedirect();
    }

    /**
     * Whether the request body was read from the client connection to its end. A streamed or discarded body is read
     * once it was consumed completely; a failed body never is. A body that failed or was streamed only in part leaves
     * its rest on the connection, where it would be parsed as the next request. So may a body that was skipped for
     * <code>Expect: 100-continue</code> (see {@link #removeBodyFromBuffer()}): the client may send it without waiting
     * for <code>100 Continue</code> (RFC 9110 10.1.1).
     */
    private boolean isClientBodyConsumed() {
        return clientBody.isRead();
    }

    protected void writeResponse(Response res) throws IOException {
        final var keepAlive = canKeepConnectionAlive(res);
        replaceConnectionOptions(res, keepAlive);
        if (headRequest)
            res.writeWithoutBody(srcOut);
        else
            res.write(srcOut, false);
        srcOut.flush();
        exchange.setTimeResSent(System.currentTimeMillis());
        exchange.collectStatistics();
    }

    /**
     * Sends the response with Membrane's own options for the client connection instead of the backend's (RFC 9110,
     * section 7.6.1). A proxy in front of Membrane would otherwise remove the fields the backend named, among them
     * fields the response flow added. An upgrade the backend accepted is sent on, and so are the protocols a 426
     * offers.
     */
    private static void replaceConnectionOptions(Response res, boolean keepAlive) {
        // An accepted upgrade must list it in Connection (RFC 9110 7.8); the connection is closed after the tunnel
        if (isAcceptedUpgrade(res))
            res.getHeader().replaceConnection(UPGRADE);
        else if (offersUpgrade(res) && keepAlive)
            res.getHeader().replaceConnection(UPGRADE);
        else if (offersUpgrade(res))
            res.getHeader().replaceConnection(UPGRADE, Header.CLOSE);
        else if (keepAlive)
            res.getHeader().replaceConnection();
        else
            res.getHeader().replaceConnection(Header.CLOSE);
    }

    /**
     * A 426 lists the protocols to upgrade to in <code>Upgrade</code> (RFC 9110, section 15.5.22), which a sender
     * lists in <code>Connection</code> (section 7.8). No tunnel is started.
     */
    private static boolean offersUpgrade(Response res) {
        return res.getStatusCode() == 426 && res.getHeader().getFirstValue(UPGRADE) != null;
    }

    private static boolean isAcceptedUpgrade(Response res) {
        return res.getStatusCode() == 101 && res.getHeader().getUpgradeProtocol() != null;
    }

    @Override
    public void shutdownInput() throws IOException {
        Util.shutdownInput(sourceSocket);
    }

    @Override
    public InetAddress getLocalAddress() {
        return sourceSocket.getLocalAddress();
    }

    @Override
    public int getLocalPort() {
        return sourceSocket.getLocalPort();
    }

    public InputStream getSrcIn() {
        return srcIn;
    }

    public OutputStream getSrcOut() {
        return srcOut;
    }

    @Override
    public String getRemoteDescription() {
        return sourceSocket.getRemoteSocketAddress().toString();
    }

    @Override
    public void removeSocketSoTimeout() throws SocketException {
        sourceSocket.setSoTimeout(0);
    }

    @Override
    public boolean isClosed() {
        return sourceSocket.isClosed();
    }

    @Override
    public void close() throws IOException {
        sourceSocket.close();
    }

    public Socket getSourceSocket() {
        return sourceSocket;
    }

    public Http2ServerHandler getHttp2ServerHandler() {
        return http2ServerHandler;
    }

    private class Expect100ContinueObserver extends AbstractMessageObserver implements NonRelevantBodyObserver {
        private final Request request;

        public Expect100ContinueObserver(Request request) {
            this.request = request;
        }

        @Override
        public void bodyRequested(AbstractBody body) {
            try {
                if (clientAwaitingContinue) {
                    log.debug("Sending 100 Continue to client");
                    // request body from client so that interceptors can handle it
                    Response.continue100().build().write(srcOut, false);
                    clientAwaitingContinue = false;
                    // remove "Expect: 100-continue" since we already sent "100 Continue"
                    request.getHeader().removeFields(Header.EXPECT);
                }
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }
    }
}
