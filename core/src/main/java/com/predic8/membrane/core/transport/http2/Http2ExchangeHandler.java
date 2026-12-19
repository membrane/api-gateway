/* Copyright 2020 predic8 GmbH, www.predic8.com

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

   http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License. */

package com.predic8.membrane.core.transport.http2;

import com.google.common.collect.ImmutableList;
import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.http.*;
import com.predic8.membrane.core.interceptor.FlowController;
import com.predic8.membrane.core.transport.Transport;
import com.predic8.membrane.core.transport.http.*;
import com.predic8.membrane.core.transport.http2.frame.Frame;
import com.predic8.membrane.core.transport.http2.frame.RstStreamFrame;
import com.predic8.membrane.core.util.EndOfStreamException;
import com.twitter.hpack.Encoder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.net.ssl.SSLException;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.List;

import static com.predic8.membrane.core.exceptions.ProblemDetails.badGateway;
import static com.predic8.membrane.core.exceptions.ProblemDetails.internal;
import static com.predic8.membrane.core.exchange.ExchangeState.COMPLETED;
import static com.predic8.membrane.core.http.Response.notImplemented;
import static com.predic8.membrane.core.transport.http2.frame.Error.ERROR_INTERNAL_ERROR;
import static com.predic8.membrane.core.transport.http2.frame.Frame.*;
import static com.predic8.membrane.core.transport.http2.frame.HeadersFrame.FLAG_END_HEADERS;
import static com.predic8.membrane.core.transport.http2.frame.HeadersFrame.FLAG_END_STREAM;
import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static java.util.Locale.ROOT;

public class Http2ExchangeHandler implements Runnable {
    private static final Logger log = LoggerFactory.getLogger(Http2ExchangeHandler.class.getName());

    private static final AbstractBodyTransferer DROPPING_TRANSFERER = new AbstractBodyTransferer() {
        @Override
        public void write(byte[] content, int i, int length) {
        }

        @Override
        public void write(Chunk chunk) {
        }

        @Override
        public void finish(Header header) {
        }
    };

    private final StreamInfo streamInfo;
    private final Transport transport;
    private final FrameSender sender;
    private final Settings peerSettings;
    private final PeerFlowControl peerFlowControl;
    private final Exchange exchange;
    private final boolean showSSLExceptions;
    private final String remoteAddr;
    private final int streamId;

    public Http2ExchangeHandler(StreamInfo streamInfo, Transport transport, FrameSender sender, Settings peerSettings, PeerFlowControl peerFlowControl, Exchange exchange, boolean showSSLExceptions, String remoteAddr) {
        this.streamInfo = streamInfo;
        this.transport = transport;
        this.sender = sender;
        this.peerSettings = peerSettings;
        this.peerFlowControl = peerFlowControl;
        this.exchange = exchange;
        this.showSSLExceptions = showSSLExceptions;
        this.remoteAddr = remoteAddr;
        streamId = streamInfo.getStreamId();
    }

    @Override
    public void run() {
        // TODO: update endpointListener to indicate whether any streams are currently processed within this HTTP/2 connection
        try {
            updateThreadName(true);

            process();


            exchange.detach();
        } catch (SocketTimeoutException e) {
            log.debug("Socket timed out");
        } catch (SocketException se) {
            log.debug("client socket closed");
        } catch (SSLException s) {
            if(showSSLExceptions) {
                if (s.getCause() instanceof SSLException cause) {
                    logSSLException(cause);
                    return;
                }
                logSSLException(s);
            }
        } catch (EndOfStreamException e) {
            log.debug("stream closed");
        } catch (AbortException e) {
            log.debug("exchange aborted.");
        } catch (NoMoreRequestsException e) {
            // happens at the end of a keep-alive connection
        } catch (NoResponseException e) {
            log.debug("No response received. Maybe increase the keep-alive timeout on the server.");
        } catch (EOFWhileReadingFirstLineException e) {
            log.debug("Client connection terminated before line was read. Line so far: ({})",e.getLineSoFar());
        } catch (WritingBodyException e) {
            // Like a client closing an HTTP/1.1 connection, see AbstractHttpHandler.logWritingBodyException
            if (isStreamClosed(e))
                log.info("Client closed HTTP/2 stream {} while the response body was being written.", streamId);
            else
                log.error("", e);
        } catch (Exception e) {
            log.error("", e);
        } finally {
            closeConnections();
            exchange.detach();
            updateThreadName(false);
        }
    }

    /** Whether the stream was closed, e.g. reset by the client, while the body waited for flow-control window. */
    static boolean isStreamClosed(Throwable e) {
        for (var cause = e; cause != null; cause = cause.getCause())
            if (cause instanceof StreamClosedException)
                return true;
        return false;
    }

    private static void logSSLException(SSLException s) {
        if (s.getCause() instanceof SocketException)
            log.debug("ssl socket closed");
        else
            log.error("", s);
    }

    private void process() throws Exception {
        if (!transport.getMethodValidator().isValid(exchange.getRequest().getMethod())) {
            log.debug("Rejecting HTTP/2 request with invalid method: {}", exchange.getRequest().getMethod());
            var response = notImplemented().build();
            exchange.setResponse(response);
            writeResponse(response);
            return;
        }

        try {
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
            writeResponse(exchange.getResponse());
            exchange.setCompleted();
            log.debug("exchange set completed");
        } catch (Exception e) {
            exchange.finishExchange(true, e.getMessage());
            throw e;
        }
    }

    private void invokeHandlers() throws AbortException {
        try {
            getFlowController().invokeRequestHandlers(exchange, transport.getFlow());
            if (exchange.getResponse() == null)
                throw new AbortException("No response was generated by the interceptor chain.");
        } catch (Exception e) {
            if (exchange.getResponse() == null)
                exchange.setResponse( generateErrorResponse(e));
            switch (e) {
                case AbortException abortException ->
                        throw abortException; // TODO: migrate catch logic into this method
                case NoMoreRequestsException noMoreRequestsException -> throw noMoreRequestsException;
                case NoResponseException noResponseException -> throw noResponseException;
                case EOFWhileReadingFirstLineException eofWhileReadingFirstLineException ->
                        throw eofWhileReadingFirstLineException;
                default -> {
                }
            }
            log.warn("An exception occurred while handling a request: ", e);
        }
    }

    private FlowController getFlowController() {
        return transport.getRouter().getFlowController();
    }

    private Response generateErrorResponse(Exception e) {
        return internal(transport.getRouter().getConfiguration().isProduction(),"http2-exchange-handler")
                .exception(e)
                .build();
    }

    private void updateThreadName(boolean fromConnection) {
        if (fromConnection) {
            String sb = HttpServerThreadFactory.DEFAULT_THREAD_NAME +
                        " " +
                        remoteAddr +
                        " stream " +
                        streamId;
            Thread.currentThread().setName(sb);
        } else {
            Thread.currentThread().setName(HttpServerThreadFactory.DEFAULT_THREAD_NAME);
        }
    }

    protected void writeResponse(Response response) throws Exception {
        var res = response;
        try {
            sendHeaders(res);
        } catch (HeaderListTooLargeException e) {
            // The client might drop such a response, or close the connection (RFC 9113 §6.5.2).
            log.warn("Answering 502 on HTTP/2 stream {} instead of the response: {}", streamId, e.getMessage());
            dropBody(res);
            res = badGateway(transport.getRouter().getConfiguration().isProduction(), "http2-exchange-handler")
                    .detail("The response header fields exceed the size the client accepts.")
                    .build();
            exchange.setResponse(res);
            sendHeaders(res);
        }

        writeMessageBody(streamId, streamInfo, sender, peerSettings, peerFlowControl, res, false);

        exchange.setTimeResSent(System.currentTimeMillis());
        exchange.collectStatistics();
    }

    /**
     * Reads the rest of a body that is not sent, so that the backend's stream or connection completes. Unlike
     * {@link Message#discardBody()}, does not keep it: that would read an HTTP/2 body, of any size, into memory.
     */
    static void dropBody(Message message) {
        try {
            message.getBody().write(DROPPING_TRANSFERER, false);
        } catch (RuntimeException e) {
            log.debug("Could not read the body that is not sent: {}", e.getMessage());
        }
    }

    private void sendHeaders(Response res) throws IOException {
        sender.send(streamId, (encoder, peerSettings) -> createHeadersFrames(res, res.getHeader(), streamId, encoder, peerSettings, false));
    }

    /**
     * @param retainCopy whether the body has to survive this write, because the caller may send the
     *                   message again. Only the client (request) path can retry.
     */
    public static void writeMessageBody(final int streamId, final StreamInfo streamInfo, final FrameSender sender, final Settings peerSettings, final PeerFlowControl peerFlowControl, Message res, boolean retainCopy) {
        res.getBody().write(new AbstractBodyTransferer() {
            @Override
            public void write(byte[] content, int i, int length) throws IOException {
                sendData(content, i, length);
            }

            private void sendData(byte[] content, int offset, int length) throws IOException {
                int mOffset = offset;
                while (mOffset < offset + length) {
                    final var wantLength = Math.min(peerSettings.getMaxFrameSize(), length - (mOffset - offset));

                    // as we do not send padding, the frame is as long as the window both the stream and the
                    // connection grant. The stream comes first: the connection window is shared with other streams.
                    final var streamLength = streamInfo.getPeerFlowControl().reserve(wantLength, streamInfo);
                    final var mLength = peerFlowControl.reserve(streamLength, streamInfo);
                    if (mLength < streamLength)
                        streamInfo.getPeerFlowControl().unreserve(streamLength - mLength);

                    Frame frame = new Frame();
                    frame.fill(TYPE_DATA,
                            0,
                            streamId,
                            content,
                            mOffset,
                            mLength);

                    sender.sendData(frame);

                    mOffset += mLength;
                }
            }

            @Override
            public void write(Chunk chunk) throws IOException {
                sendData(chunk.content(), 0, chunk.getLength());
            }

            @Override
            public void finish(Header header) throws IOException {
                if (header != null) {
                    // wait for sender queue to empty
                    // TODO: this could be solved via synchronization
                    while (!streamInfo.getDataFramesToBeSent().isEmpty()) {
                        if (sender.isStopped())
                            throw new IOException("HTTP/2 frame sender stopped before the trailer could be sent");
                        try {
                            Thread.sleep(50);
                        } catch (InterruptedException e) {
                            throw new RuntimeException(e);
                        }
                    }
                    try {
                        sender.send(streamId, (encoder, peerSettings) -> createHeadersFrames(null, header, streamId, encoder, peerSettings, true));
                        return;
                    } catch (HeaderListTooLargeException e) {
                        // The stream still has to end.
                        log.warn("Dropping the trailer on HTTP/2 stream {}: {}", streamId, e.getMessage());
                    }
                }
                Frame frame = new Frame();
                frame.fill(TYPE_DATA,
                        FLAG_END_STREAM,
                        streamId,
                        null,
                        0,
                        0);

                sender.sendData(frame);
            }
        }, retainCopy);

    }

    /**
     * @throws HeaderListTooLargeException if the fields exceed the peer's SETTINGS_MAX_HEADER_LIST_SIZE. Checked before
     *         anything is encoded, so the HPACK state stays in sync with the peer's.
     */
    public static List<Frame> createHeadersFrames(Message res, Header header, int streamId, Encoder encoder, Settings peerSettings, boolean isAtEof) throws IOException {
        final var fields = new ArrayList<String[]>();
        if (res instanceof Request req) {
            fields.add(new String[]{":method", req.getMethod()});
            fields.add(new String[]{":scheme", "https"});
            fields.add(new String[]{":path", req.getUri()});
            // RFC 9113, section 8.3.1: omit :authority when there is no authority to send.
            final var host = req.getHeader().getHost();
            if (host != null)
                fields.add(new String[]{":authority", host});
        }
        if (res instanceof Response response) {
            fields.add(new String[]{":status", "" + response.getStatusCode()});
        }

        for (HeaderField hf : header.getAllHeaderFields()) {
            String key = hf.getHeaderName().toString().toLowerCase(ROOT);
            if ("keep-alive".equals(key) || "proxy-connection".equals(key) || "transfer-encoding".equals(key) || "upgrade".equals(key) || "connection".equals(key) || "host".equals(key))
                continue;

            fields.add(new String[]{key, hf.getValue()});
        }

        final var maxHeaderListSize = peerSettings.getMaxHeaderListSize();
        final var headerListSize = headerListSize(fields);
        if (maxHeaderListSize >= 0 && headerListSize > maxHeaderListSize)
            throw new HeaderListTooLargeException("The header fields on HTTP/2 stream %d take %d bytes, more than the SETTINGS_MAX_HEADER_LIST_SIZE of %d bytes the peer announced."
                    .formatted(streamId, headerListSize, maxHeaderListSize));

        ByteArrayOutputStream baos = new ByteArrayOutputStream();

        encoder.setMaxHeaderTableSize(baos, peerSettings.getHeaderTableSize());

        StringBuilder sb = null;
        if (log.isDebugEnabled()) {
            sb = new StringBuilder();
            sb.append("Headers on stream ");
            sb.append(streamId);
            sb.append(":\n");
        }

        for (String[] field : fields)
            encodeHeader(encoder, baos, sb, field[0], field[1]);

        if (sb != null)
            log.debug(sb.toString());

        return constructFrames(streamId, peerSettings, isAtEof, baos.toByteArray());
    }

    /** The size of a header list as SETTINGS_MAX_HEADER_LIST_SIZE counts it: name, value and 32 bytes per field (RFC 9113 §6.5.2). */
    static long headerListSize(List<String[]> fields) {
        long size = 0;
        for (String[] field : fields)
            // Encoded byte for byte, see encodeHeader
            size += field[0].length() + field[1].length() + 32L;
        return size;
    }

    private static void encodeHeader(Encoder encoder, ByteArrayOutputStream baos, StringBuilder sb, String key, String val) throws IOException {
        boolean sensitive = "set-cookie".equals(key);
        // Byte for byte, as Header.write does for HTTP/1.1
        encoder.encodeHeader(baos, key.getBytes(ISO_8859_1), val.getBytes(ISO_8859_1), sensitive);
        logHeader(sb, key, val, sensitive);
    }

    private static void logHeader(StringBuilder sb, String key, String val, boolean sensitive) {
        if (sb != null) {
            sb.append(key);
            sb.append(": ");
            sb.append(val);
            if (sensitive)
                sb.append("    (sensitive)");
            sb.append("\n");
        }
    }

    private static List<Frame> constructFrames(int streamId, Settings peerSettings, boolean isAtEof, byte[] buffer) {
        List<Frame> frames = new ArrayList<>();

        int maxFrameSize = peerSettings.getMaxFrameSize();
        for (int offset = 0; offset < buffer.length; offset += maxFrameSize) {
            frames.add(constructFrame(streamId, isAtEof, buffer, maxFrameSize, offset));
        }
        return frames;
    }

    private static Frame constructFrame(int streamId, boolean isAtEof, byte[] buffer, int maxFrameSize, int offset) {
        Frame frame = new Frame();
        frame.fill(
                offset == 0 ? TYPE_HEADERS : TYPE_CONTINUATION,
                (isLast(buffer, maxFrameSize, offset) ? FLAG_END_HEADERS : 0) + (isAtEof ? FLAG_END_STREAM : 0),
                streamId,
                buffer,
                offset,
                Math.min(maxFrameSize, buffer.length - offset)
        );
        return frame;
    }

    private static boolean isLast(byte[] buffer, int maxFrameSize, int offset) {
        return offset + maxFrameSize >= buffer.length;
    }

    private void removeBodyFromBuffer() {
        // TODO: is there anything to do here?
    }

    private void closeConnections() {
        // TODO: improve condition for RST_STREAM
        if (exchange.getStatus() != COMPLETED) {
            try {
                sender.send(streamId, (encoder, peerSettings) -> ImmutableList.of(RstStreamFrame.construct(streamId,
                        ERROR_INTERNAL_ERROR)));
            } catch (IOException e) {
                // do nothing
            }
        }
    }


}
