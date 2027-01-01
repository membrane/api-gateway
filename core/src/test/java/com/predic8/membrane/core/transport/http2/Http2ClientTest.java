/* Copyright 2026 predic8 GmbH, www.predic8.com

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

import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.http.MalformedHeaderException;
import com.predic8.membrane.core.http.ReadingBodyException;
import com.predic8.membrane.core.http.Response;
import com.predic8.membrane.core.router.DefaultRouter;
import com.predic8.membrane.core.transport.http.Connection;
import com.predic8.membrane.core.transport.http.client.HttpClientConfiguration;
import com.twitter.hpack.Encoder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URISyntaxException;
import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import static com.predic8.membrane.core.http.Request.get;
import static com.predic8.membrane.core.http.Request.post;
import static com.predic8.membrane.core.transport.http2.frame.Error.ERROR_CANCEL;
import static com.predic8.membrane.core.transport.http2.frame.Error.ERROR_FLOW_CONTROL_ERROR;
import static com.predic8.membrane.core.transport.http2.frame.Error.ERROR_PROTOCOL_ERROR;
import static com.predic8.membrane.core.transport.http2.frame.Frame.*;
import static com.predic8.membrane.core.transport.http2.frame.DataFrame.FLAG_END_STREAM;
import static com.predic8.membrane.core.transport.http2.frame.SettingsFrame.ID_SETTINGS_MAX_HEADER_LIST_SIZE;
import static java.nio.charset.StandardCharsets.US_ASCII;
import static org.junit.jupiter.api.Assertions.*;

class Http2ClientTest {

    /** Length of the HTTP/2 client connection preface. */
    private static final int PREFACE_LENGTH = 24;

    /** Default HTTP/2 flow-control window of a stream and of the connection. */
    private static final int INITIAL_WINDOW_SIZE = 65535;

    /** Default maximum DATA frame payload. */
    private static final int MAX_FRAME_SIZE = 16384;

    /** HEADERS frame on stream 1 with END_STREAM and END_HEADERS, HPACK-encoded ":status: 200". */
    private static final byte[] RESPONSE_HEADERS_200_END_STREAM = {0, 0, 1, 0x1, 0x5, 0, 0, 0, 1, (byte) 0x88};

    /** HEADERS frame on stream 3 with END_STREAM and END_HEADERS, HPACK-encoded ":status: 200". */
    private static final byte[] RESPONSE_HEADERS_200_END_STREAM_3 = {0, 0, 1, 0x1, 0x5, 0, 0, 0, 3, (byte) 0x88};

    /** WINDOW_UPDATE frame on stream 1 with an increment of 1. */
    private static final byte[] WINDOW_UPDATE_1 = {0, 0, 4, 0x8, 0, 0, 0, 0, 1, 0, 0, 0, 1};

    /** WINDOW_UPDATE frame on stream 1 with an increment of 65535, the initial window size. */
    private static final byte[] WINDOW_UPDATE_1_INITIAL_WINDOW_SIZE = {0, 0, 4, 0x8, 0, 0, 0, 0, 1, 0, 0, (byte) 0xff, (byte) 0xff};

    /** HEADERS frame on stream 1 with END_HEADERS only, HPACK-encoded ":status: 200", so a body has to follow. */
    private static final byte[] RESPONSE_HEADERS_200 = {0, 0, 1, 0x1, 0x4, 0, 0, 0, 1, (byte) 0x88};

    /** DATA frame on stream 1 without END_STREAM, carrying "ab". */
    private static final byte[] DATA_1_AB = {0, 0, 2, 0x0, 0, 0, 0, 0, 1, 'a', 'b'};

    /** Empty CONTINUATION frame on stream 1 with END_HEADERS. */
    private static final byte[] CONTINUATION_1_END_HEADERS = {0, 0, 0, 0x9, 0x4, 0, 0, 0, 1};

    /** SETTINGS frame with MAX_CONCURRENT_STREAMS = 1. */
    private static final byte[] SETTINGS_MAX_CONCURRENT_STREAMS_1 = {0, 0, 6, 0x4, 0, 0, 0, 0, 0, 0, 0x3, 0, 0, 0, 1};

    /** SETTINGS frame with MAX_HEADER_LIST_SIZE = 200. */
    private static final byte[] SETTINGS_MAX_HEADER_LIST_SIZE_200 = {0, 0, 6, 0x4, 0, 0, 0, 0, 0, 0, 0x6, 0, 0, 0, (byte) 200};

    /** SETTINGS frame with INITIAL_WINDOW_SIZE = 2^31-1, the largest value RFC 9113 §6.5.2 allows. */
    private static final byte[] SETTINGS_MAX_INITIAL_WINDOW_SIZE = {0, 0, 6, 0x4, 0, 0, 0, 0, 0, 0, 0x4, 0x7f, (byte) 0xff, (byte) 0xff, (byte) 0xff};

    /** PRIORITY frame on the idle stream 5: no dependency, weight 16. */
    private static final byte[] PRIORITY_5 = {0, 0, 5, 0x2, 0, 0, 0, 0, 5, 0, 0, 0, 0, 15};

    /** RST_STREAM frame on stream 1 with error code REFUSED_STREAM. */
    private static final byte[] RST_STREAM_1_REFUSED_STREAM = {0, 0, 4, 0x3, 0, 0, 0, 0, 1, 0, 0, 0, 0x7};

    /** RST_STREAM frame on stream 1 with error code NO_ERROR. */
    private static final byte[] RST_STREAM_1_NO_ERROR = {0, 0, 4, 0x3, 0, 0, 0, 0, 1, 0, 0, 0, 0};

    /** RST_STREAM frame on stream 1 with error code CANCEL. */
    private static final byte[] RST_STREAM_1_CANCEL = {0, 0, 4, 0x3, 0, 0, 0, 0, 1, 0, 0, 0, 0x8};

    /** PING frame without ACK and with an all-zero payload. */
    private static final byte[] PING = {0, 0, 8, 0x6, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0};

    /** GOAWAY frame with last-stream-id 0 and NO_ERROR: the peer processed no stream. */
    private static final byte[] GOAWAY_LAST_STREAM_0 = {0, 0, 8, 0x7, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0};

    /** GOAWAY frame with last-stream-id 1 and NO_ERROR: the peer may still answer stream 1. */
    private static final byte[] GOAWAY_LAST_STREAM_1 = {0, 0, 8, 0x7, 0, 0, 0, 0, 0, 0, 0, 0, 1, 0, 0, 0, 0};

    @Test
    void closeImmediatelyFailsPendingCall() throws Exception {
        assertPendingCallFails((client, peer) -> client.closeImmediately());
    }

    @Test
    void closeFailsPendingCall() throws Exception {
        assertPendingCallFails((client, peer) -> client.close());
    }

    @Test
    void peerDisconnectFailsPendingCall() throws Exception {
        assertPendingCallFails((client, peer) -> peer.close());
    }

    @Test
    void peerResetFailsPendingCall() throws Exception {
        final var e = assertPendingCallFails((client, peer) -> {
            peer.getOutputStream().write(RST_STREAM_1_REFUSED_STREAM);
            peer.getOutputStream().flush();
        });
        assertTrue(e.getMessage().contains("reset by the peer"), e.getMessage());
    }

    /** The peer did not process a refused stream (RFC 9113 §8.7), so the call may be retried for every method. */
    @Test
    void refusedStreamFailsCallAsUnprocessed() throws Exception {
        final var e = assertPendingCallFails((client, peer) -> {
            peer.getOutputStream().write(RST_STREAM_1_REFUSED_STREAM);
            peer.getOutputStream().flush();
        });
        assertInstanceOf(StreamNotProcessedException.class, e);
    }

    /**
     * A WINDOW_UPDATE that makes the stream window exceed 2^31-1 is a stream error of type FLOW_CONTROL_ERROR
     * (RFC 9113 §6.9.1). The stream is reset, so no response will arrive and the call fails.
     */
    @Test
    void windowUpdateBeyondTheMaximumFailsCall() throws Exception {
        final var e = assertPendingCallFails((client, peer) -> {
            peer.getOutputStream().write(new byte[]{0, 0, 4, TYPE_WINDOW_UPDATE, 0, 0, 0, 0, 1, 0x7F, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF});
            peer.getOutputStream().flush();
            assertEquals(ERROR_FLOW_CONTROL_ERROR, readUntilFrame(peer.getInputStream(), TYPE_RST_STREAM)[3]);
        });
        assertTrue(e.getMessage().contains("flow-control window"), e.getMessage());
    }

    /**
     * DATA beyond the receive window resets the stream with FLOW_CONTROL_ERROR (RFC 9113 §6.9.1), and the body read
     * fails. 8 frames exceed the 131070 bytes announced.
     */
    @Test
    void dataBeyondTheWindowFailsBodyRead() throws Exception {
        final var router = new DefaultRouter();
        try (final var backend = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            backend.setSoTimeout(2000);
            final var connection = createConnection(router, backend);
            try (final var peer = backend.accept()) {
                peer.setSoTimeout(2000);
                final var client = new Http2Client(connection, false);
                final var call = callAsync(client);

                readUntilRequestHeaders(peer);
                peer.getOutputStream().write(RESPONSE_HEADERS_200);
                for (int i = 0; i < 8; i++) {
                    peer.getOutputStream().write(new byte[]{0, 0x40, 0, TYPE_DATA, 0, 0, 0, 0, 1});
                    peer.getOutputStream().write(new byte[16384]);
                }
                peer.getOutputStream().flush();
                assertEquals(ERROR_FLOW_CONTROL_ERROR, readUntilFrame(peer.getInputStream(), TYPE_RST_STREAM)[3]);

                final var response = call.get(2, TimeUnit.SECONDS);
                final var e = assertThrows(ReadingBodyException.class, response::getBodyAsStringDecoded);
                assertTrue(e.getCause().getMessage().contains("flow-control window"), e.getCause().getMessage());
            }
        } finally {
            router.stop();
        }
    }

    /**
     * A connection error is reported with GOAWAY (RFC 9113 §5.4.1), and then the connection is closed: nothing else
     * would close it, as its streams never reach the CLOSED state.
     */
    @Test
    void connectionErrorSendsGoawayAndClosesTheConnection() throws Exception {
        final var router = new DefaultRouter();
        try (final var backend = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            backend.setSoTimeout(2000);
            final var connection = createConnection(router, backend);
            try (final var peer = backend.accept()) {
                peer.setSoTimeout(2000);
                final var client = new Http2Client(connection, false);
                final var call = callAsync(client);

                readUntilRequestHeaders(peer);
                // PING with 7 bytes: FRAME_SIZE_ERROR
                peer.getOutputStream().write(new byte[]{0, 0, 7, TYPE_PING, 0, 0, 0, 0, 0, 1, 2, 3, 4, 5, 6, 7});
                peer.getOutputStream().flush();

                assertEquals(0x6, readUntilFrame(peer.getInputStream(), TYPE_GOAWAY)[7], "FRAME_SIZE_ERROR");
                assertEquals(-1, peer.getInputStream().read(), "The connection is closed.");
                assertThrows(ExecutionException.class, () -> call.get(2, TimeUnit.SECONDS));
            }
        } finally {
            router.stop();
        }
    }

    @Test
    void cancelledStreamIsNotReportedAsUnprocessed() throws Exception {
        final var e = assertPendingCallFails((client, peer) -> {
            peer.getOutputStream().write(RST_STREAM_1_CANCEL);
            peer.getOutputStream().flush();
        });
        assertFalse(e instanceof StreamNotProcessedException);
    }

    /**
     * The peer did not process streams above the GOAWAY's last-stream-id (RFC 9113 §6.8), so their calls fail at once,
     * in a way that may be retried for every method.
     */
    @Test
    void goawayFailsUnprocessedCall() throws Exception {
        final var e = assertPendingCallFails((client, peer) -> {
            peer.getOutputStream().write(GOAWAY_LAST_STREAM_0);
            peer.getOutputStream().flush();
        });
        assertInstanceOf(StreamNotProcessedException.class, e);
    }

    @Test
    void goawayKeepsProcessedCall() throws Exception {
        final var router = new DefaultRouter();
        try (final var backend = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            backend.setSoTimeout(2000);
            final var connection = createConnection(router, backend);
            try (final var peer = backend.accept()) {
                peer.setSoTimeout(2000);
                final var client = new Http2Client(connection, false);
                final var call = callAsync(client);

                readUntilRequestHeaders(peer);
                peer.getOutputStream().write(GOAWAY_LAST_STREAM_1);
                peer.getOutputStream().write(RESPONSE_HEADERS_200_END_STREAM);
                peer.getOutputStream().flush();

                assertEquals(200, call.get(2, TimeUnit.SECONDS).getStatusCode());
            }
        } finally {
            router.stop();
        }
    }

    /**
     * After GOAWAY the connection takes no new streams: reserveStream() fails, which makes Http2ClientPool pass it over,
     * and so does a call.
     * That holds for any last-stream-id, including 2^31-1, which a peer sends to announce a graceful shutdown.
     */
    @ParameterizedTest
    @ValueSource(ints = {0, 1, Integer.MAX_VALUE})
    void goawayRejectsNewStreams(int lastStreamId) throws Exception {
        final var router = new DefaultRouter();
        try (final var backend = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            backend.setSoTimeout(2000);
            final var connection = createConnection(router, backend);
            try (final var peer = backend.accept()) {
                peer.setSoTimeout(2000);
                final var client = new Http2Client(connection, false);
                peer.getOutputStream().write(goaway(lastStreamId));
                peer.getOutputStream().flush();

                final var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
                while (client.reserveStream()) {
                    if (System.nanoTime() > deadline)
                        fail("The connection still takes new streams after GOAWAY");
                    Thread.sleep(10);
                }

                final var e = assertThrows(ExecutionException.class, () -> callAsync(client).get(2, TimeUnit.SECONDS));
                assertInstanceOf(StreamNotProcessedException.class, e.getCause().getCause());
            }
        } finally {
            router.stop();
        }
    }

    @Test
    void closeBeforeSenderStartedDoesNotFail() throws Exception {
        final var router = new DefaultRouter();
        try (final var backend = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            backend.setSoTimeout(2000);
            final var connection = createConnection(router, backend);
            // The client thread starts the frame sender only after writing the preface, so it is held back here.
            final var release = new CountDownLatch(1);
            connection.out = new FilterOutputStream(connection.out) {
                @Override
                public void write(byte[] b, int off, int len) throws IOException {
                    try {
                        release.await();
                    } catch (InterruptedException e) {
                        throw new InterruptedIOException();
                    }
                    out.write(b, off, len);
                }
            };
            try (final var ignored = backend.accept()) {
                final var client = new Http2Client(connection, false);
                try {
                    assertDoesNotThrow(client::close);
                } finally {
                    release.countDown();
                }
            }
        } finally {
            router.stop();
        }
    }

    @Test
    void closeImmediatelyFailsUploadBlockedByFlowControl() throws Exception {
        assertBlockedUploadFails((client, peer) -> client.closeImmediately());
    }

    @Test
    void closeFailsUploadBlockedByFlowControl() throws Exception {
        assertBlockedUploadFails((client, peer) -> client.close());
    }

    @Test
    void peerDisconnectFailsUploadBlockedByFlowControl() throws Exception {
        assertBlockedUploadFails((client, peer) -> peer.close());
    }

    @Test
    void peerResetFailsUploadBlockedByStreamWindow() throws Exception {
        assertBlockedUploadFails((client, peer) -> {
            peer.getOutputStream().write(RST_STREAM_1_CANCEL);
            peer.getOutputStream().flush();
        });
    }

    /** A refused stream was not processed (RFC 9113 §8.7), so the call may be retried even for a POST. */
    @Test
    void refusedStreamFailsBlockedUploadAsNotProcessed() throws Exception {
        final var e = assertBlockedUploadFails((client, peer) -> {
            peer.getOutputStream().write(RST_STREAM_1_REFUSED_STREAM);
            peer.getOutputStream().flush();
        });
        assertInstanceOf(StreamNotProcessedException.class, e);
    }

    /** The RetryHandler decides by the type, also if the response arrives before the request was sent completely. */
    @Test
    void malformedResponseFailsBlockedUploadAsMalformed() throws Exception {
        final var e = assertBlockedUploadFails((client, peer) -> {
            peer.getOutputStream().write(headersFrame(1, 0x4, new Encoder(4096), ":status", "200", "content-length", "abc"));
            peer.getOutputStream().flush();
        });
        assertInstanceOf(MalformedHeaderException.class, e);
    }

    @Test
    void peerResetFailsUploadBlockedByConnectionWindow() throws Exception {
        assertBlockedUploadFails((client, peer) -> {
            // More stream window moves the wait to the connection window.
            peer.getOutputStream().write(WINDOW_UPDATE_1_INITIAL_WINDOW_SIZE);
            peer.getOutputStream().flush();
            // Read the whole connection window: a DATA frame dropped on close would give window back and wake the writer.
            readDataBytes(peer.getInputStream(), INITIAL_WINDOW_SIZE % MAX_FRAME_SIZE);
            peer.getOutputStream().write(RST_STREAM_1_CANCEL);
            peer.getOutputStream().flush();
        });
    }

    /** A peer may answer before the whole body arrived and then stop the upload with NO_ERROR (RFC 9113 §8.1). */
    @Test
    void completeResponseThenResetKeepsResponseOfUploadBlockedByStreamWindow() throws Exception {
        final var response = blockedUpload((client, peer) -> {
            peer.getOutputStream().write(RESPONSE_HEADERS_200_END_STREAM);
            peer.getOutputStream().write(RST_STREAM_1_NO_ERROR);
            peer.getOutputStream().flush();
        }, call -> call.get(2, TimeUnit.SECONDS));
        assertEquals(200, response.getStatusCode());
    }

    @Test
    void completeResponseThenResetKeepsResponseOfUploadBlockedByConnectionWindow() throws Exception {
        final var response = blockedUpload((client, peer) -> {
            peer.getOutputStream().write(WINDOW_UPDATE_1_INITIAL_WINDOW_SIZE);
            peer.getOutputStream().flush();
            // Read the whole connection window: the dropped DATA then gives window back and wakes the writer.
            readDataBytes(peer.getInputStream(), INITIAL_WINDOW_SIZE % MAX_FRAME_SIZE);
            peer.getOutputStream().write(RESPONSE_HEADERS_200_END_STREAM);
            peer.getOutputStream().write(RST_STREAM_1_NO_ERROR);
            peer.getOutputStream().flush();
        }, call -> call.get(2, TimeUnit.SECONDS));
        assertEquals(200, response.getStatusCode());
    }

    /** Only NO_ERROR says that the response was complete (RFC 9113 §8.1): after another error code, its body may not be. */
    @Test
    void responseThenResetWithErrorFailsUploadBlockedByStreamWindow() throws Exception {
        assertBlockedUploadFails((client, peer) -> {
            peer.getOutputStream().write(RESPONSE_HEADERS_200_END_STREAM);
            peer.getOutputStream().write(RST_STREAM_1_CANCEL);
            peer.getOutputStream().flush();
        });
    }

    @Test
    void unreadableRequestBodyCancelsStream() throws Exception {
        final var router = new DefaultRouter();
        try (final var backend = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            backend.setSoTimeout(2000);
            final var connection = createConnection(router, backend);
            try (final var peer = backend.accept()) {
                peer.setSoTimeout(2000);
                final var client = new Http2Client(connection, false);
                final var exc = post("http://localhost/").header("Host", "localhost").body(new InputStream() {
                    @Override
                    public int read() throws IOException {
                        throw new IOException("Upload aborted");
                    }
                }).buildExchange();

                assertThrows(ReadingBodyException.class, () -> client.doCall(exc, false));

                final var in = peer.getInputStream();
                in.readNBytes(PREFACE_LENGTH);
                assertEquals(ERROR_CANCEL, readUntilFrame(in, TYPE_RST_STREAM)[3]);
                assertTrue(client.isIdle(), "A cancelled stream must not keep the connection busy");
            }
        } finally {
            router.stop();
        }
    }

    /**
     * The peer may answer before the request body has been sent completely (RFC 9113 §8.1). If reading the
     * rest of the body fails then, the stream is still open on our side and has to be cancelled as well.
     */
    @Test
    void unreadableRequestBodyAfterEarlyResponseCancelsStream() throws Exception {
        final var router = new DefaultRouter();
        try (final var backend = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            backend.setSoTimeout(2000);
            final var connection = createConnection(router, backend);
            try (final var peer = backend.accept()) {
                peer.setSoTimeout(2000);
                final var client = new Http2Client(connection, false);
                final var responseReceived = new CountDownLatch(1);
                final var call = callAsync(client, post("http://localhost/").header("Host", "localhost").body(new InputStream() {
                    @Override
                    public int read() throws IOException {
                        try {
                            responseReceived.await();
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                        throw new IOException("Upload aborted");
                    }
                }).buildExchange());

                readUntilRequestHeaders(peer);
                peer.getOutputStream().write(RESPONSE_HEADERS_200_END_STREAM);
                // Frames are handled in order, so once the PING is acknowledged, the response has been received.
                peer.getOutputStream().write(PING);
                peer.getOutputStream().flush();
                final var in = peer.getInputStream();
                readUntilFrame(in, TYPE_PING);
                responseReceived.countDown();

                assertThrows(ExecutionException.class, () -> call.get(2, TimeUnit.SECONDS));
                assertEquals(ERROR_CANCEL, readUntilFrame(in, TYPE_RST_STREAM)[3]);
                awaitIdle(client);
            }
        } finally {
            router.stop();
        }
    }

    @Test
    void peerDisconnectAfterResponseKeepsResponse() throws Exception {
        final var router = new DefaultRouter();
        try (final var backend = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            backend.setSoTimeout(2000);
            final var connection = createConnection(router, backend);
            try (final var peer = backend.accept()) {
                peer.setSoTimeout(2000);
                final var client = new Http2Client(connection, false);
                final var call = callAsync(client);

                readUntilRequestHeaders(peer);
                peer.getOutputStream().write(RESPONSE_HEADERS_200_END_STREAM);
                peer.getOutputStream().flush();
                peer.close();

                assertEquals(200, call.get(2, TimeUnit.SECONDS).getStatusCode());
            }
        } finally {
            router.stop();
        }
    }

    /**
     * The peer may answer completely and disconnect before the end of the request is sent. That is the case for a
     * request without a body as well, as its END_STREAM is sent after its HEADERS.
     */
    @Test
    void completeResponseThenDisconnectBeforeRequestEndKeepsResponse() throws Exception {
        final var response = disconnectBeforeRequestEnd(RESPONSE_HEADERS_200, dataFrame(1, true, "ab")).get(2, TimeUnit.SECONDS);
        assertEquals(200, response.getStatusCode());
        assertEquals("ab", response.getBodyAsStringDecoded());
    }

    @Test
    void completeResponseWithoutBodyThenDisconnectBeforeRequestEndKeepsResponse() throws Exception {
        assertEquals(200, disconnectBeforeRequestEnd(RESPONSE_HEADERS_200_END_STREAM).get(2, TimeUnit.SECONDS).getStatusCode());
    }

    /** Without END_STREAM, the rest of the response is missing. */
    @Test
    void incompleteResponseThenDisconnectBeforeRequestEndFailsCall() throws Exception {
        final var call = disconnectBeforeRequestEnd(RESPONSE_HEADERS_200, DATA_1_AB);
        assertThrows(ExecutionException.class, () -> call.get(2, TimeUnit.SECONDS));
    }

    @Test
    void completeResponseThenDisconnectKeepsResponseOfBlockedUpload() throws Exception {
        final var response = blockedUpload((client, peer) -> {
            peer.getOutputStream().write(RESPONSE_HEADERS_200_END_STREAM);
            peer.shutdownOutput();
        }, call -> call.get(2, TimeUnit.SECONDS));
        assertEquals(200, response.getStatusCode());
    }

    @Test
    void incompleteResponseThenDisconnectFailsBlockedUpload() throws Exception {
        assertBlockedUploadFails((client, peer) -> {
            peer.getOutputStream().write(RESPONSE_HEADERS_200);
            peer.getOutputStream().write(DATA_1_AB);
            peer.shutdownOutput();
        });
    }

    /** The body of the request only ends once the client noticed that the peer sent the frames and disconnected. */
    private static CompletableFuture<Response> disconnectBeforeRequestEnd(byte[]... responseFrames) throws Exception {
        final var router = new DefaultRouter();
        try (final var backend = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            backend.setSoTimeout(2000);
            final var connection = createConnection(router, backend);
            final var socket = connection.socket; // the connection forgets it when it is closed
            try (final var peer = backend.accept()) {
                peer.setSoTimeout(2000);
                final var client = new Http2Client(connection, false);
                final var disconnected = new CountDownLatch(1);
                final var call = callAsync(client, post("http://localhost/").header("Host", "localhost").body(new InputStream() {
                    @Override
                    public int read() throws IOException {
                        try {
                            disconnected.await();
                        } catch (InterruptedException e) {
                            throw new IOException(e);
                        }
                        return -1;
                    }
                }).buildExchange());

                try {
                    readUntilRequestHeaders(peer);
                    for (final var frame : responseFrames)
                        peer.getOutputStream().write(frame);
                    peer.shutdownOutput();

                    // The receiver closes the connection after it stopped the frame sender
                    final var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
                    while (!socket.isClosed()) {
                        if (System.nanoTime() > deadline)
                            fail("The client did not close the connection after the peer disconnected");
                        Thread.sleep(10);
                    }
                } finally {
                    disconnected.countDown();
                }
                call.handle((response, e) -> null).get(2, TimeUnit.SECONDS);
                return call;
            }
        } finally {
            router.stop();
        }
    }

    /**
     * A closed stream must not count against the peer's MAX_CONCURRENT_STREAMS, otherwise a pooled
     * connection can no longer be reused once that many requests have been sent over it.
     */
    @Test
    void closedStreamDoesNotCountAgainstConcurrentStreamLimit() throws Exception {
        final var router = new DefaultRouter();
        try (final var backend = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            backend.setSoTimeout(2000);
            final var connection = createConnection(router, backend);
            try (final var peer = backend.accept()) {
                peer.setSoTimeout(2000);
                peer.getOutputStream().write(SETTINGS_MAX_CONCURRENT_STREAMS_1);
                peer.getOutputStream().flush();
                final var client = new Http2Client(connection, false);

                // Like Http2ClientPool, reserve a stream before each call.
                assertTrue(client.reserveStream());
                final var call = callAsync(client);
                readUntilRequestHeaders(peer);
                peer.getOutputStream().write(RESPONSE_HEADERS_200_END_STREAM);
                peer.getOutputStream().flush();
                assertEquals(200, call.get(2, TimeUnit.SECONDS).getStatusCode());
                awaitIdle(client);

                assertTrue(client.reserveStream(), "The connection has no open stream, so it must accept another one");
            }
        } finally {
            router.stop();
        }
    }

    /**
     * A request over the backend's SETTINGS_MAX_HEADER_LIST_SIZE is not sent (RFC 9113 §6.5.2). Its stream was never
     * opened, so it is not reset, and it does not count against the concurrent stream limit.
     */
    @Test
    void requestOverPeerMaxHeaderListSizeIsNotSent() throws Exception {
        final var router = new DefaultRouter();
        try (final var backend = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            backend.setSoTimeout(2000);
            final var connection = createConnection(router, backend);
            try (final var peer = backend.accept()) {
                peer.setSoTimeout(2000);
                peer.getOutputStream().write(SETTINGS_MAX_HEADER_LIST_SIZE_200);
                peer.getOutputStream().write(SETTINGS_MAX_CONCURRENT_STREAMS_1);
                peer.getOutputStream().flush();
                final var client = new Http2Client(connection, false);
                final var in = peer.getInputStream();
                in.readNBytes(PREFACE_LENGTH);
                awaitSettingsAck(in);
                awaitSettingsAck(in);

                assertTrue(client.reserveStream());
                final var tooLarge = callAsync(client, get("http://localhost/").header("Host", "localhost")
                        .header("X-Big", "x".repeat(200)).buildExchange());
                final var e = assertThrows(ExecutionException.class, () -> tooLarge.get(2, TimeUnit.SECONDS));
                assertInstanceOf(HeaderListTooLargeException.class, e.getCause().getCause());

                assertTrue(client.reserveStream(), "The refused request must not occupy a stream");
                final var call = callAsync(client);
                // The first frame for any stream is the HEADERS of the second call: no RST_STREAM for the refused one.
                final var header = in.readNBytes(9);
                while (header[3] == TYPE_SETTINGS || header[3] == TYPE_WINDOW_UPDATE) {
                    in.readNBytes(((header[0] & 0xff) << 16) | ((header[1] & 0xff) << 8) | (header[2] & 0xff));
                    System.arraycopy(in.readNBytes(9), 0, header, 0, 9);
                }
                assertEquals(TYPE_HEADERS, header[3]);
                in.readNBytes(((header[0] & 0xff) << 16) | ((header[1] & 0xff) << 8) | (header[2] & 0xff));
                final var streamId = ByteBuffer.wrap(header, 5, 4).getInt();
                peer.getOutputStream().write(headersFrame(streamId, 0x5, new Encoder(4096), ":status", "200"));
                peer.getOutputStream().flush();
                assertEquals(200, call.get(2, TimeUnit.SECONDS).getStatusCode());
            }
        } finally {
            router.stop();
        }
    }

    /** Reads frames until a SETTINGS acknowledgement arrives: the client applied the SETTINGS before it. */
    private static void awaitSettingsAck(InputStream in) throws IOException {
        while (readUntilFrame(in, TYPE_SETTINGS).length != 0) {
            // the client's own SETTINGS
        }
    }

    @Test
    void largestInitialWindowSizeIsAccepted() throws Exception {
        final var router = new DefaultRouter();
        try (final var backend = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            backend.setSoTimeout(2000);
            final var connection = createConnection(router, backend);
            try (final var peer = backend.accept()) {
                peer.setSoTimeout(2000);
                peer.getOutputStream().write(SETTINGS_MAX_INITIAL_WINDOW_SIZE);
                peer.getOutputStream().flush();
                final var client = new Http2Client(connection, false);
                final var call = callAsync(client);

                readUntilRequestHeaders(peer);
                peer.getOutputStream().write(RESPONSE_HEADERS_200_END_STREAM);
                peer.getOutputStream().flush();

                assertEquals(200, call.get(2, TimeUnit.SECONDS).getStatusCode());
            }
        } finally {
            router.stop();
        }
    }

    /**
     * Interim 1xx responses precede the final response on the same stream (RFC 9113 §8.1). The call
     * has to return the final response, and the 1xx headers must not end up in it.
     */
    @Test
    void interimResponseIsSkipped() throws Exception {
        final var router = new DefaultRouter();
        try (final var backend = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            backend.setSoTimeout(2000);
            final var connection = createConnection(router, backend);
            try (final var peer = backend.accept()) {
                peer.setSoTimeout(2000);
                final var client = new Http2Client(connection, false);
                final var call = callAsync(client);

                readUntilRequestHeaders(peer);
                final var encoder = new Encoder(4096);
                peer.getOutputStream().write(headersFrame(1, 0x4, encoder, ":status", "103", "link", "</style.css>; rel=preload"));
                peer.getOutputStream().write(headersFrame(1, 0x5, encoder, ":status", "200", "x-final", "yes"));
                peer.getOutputStream().flush();

                final var response = call.get(2, TimeUnit.SECONDS);
                assertEquals(200, response.getStatusCode());
                assertEquals("yes", response.getHeader().getFirstValue("x-final"));
                assertNull(response.getHeader().getFirstValue("link"));
                assertFalse(response.getBody().hasTrailer());
            }
        } finally {
            router.stop();
        }
    }

    /**
     * The stream is reset with PROTOCOL_ERROR (RFC 9113 §5.4.2, §8.1.1), also if the malformed header block ends
     * the stream: the stream error is detected before the block's END_STREAM takes effect.
     */
    @ParameterizedTest(name = "endStream={0}")
    @ValueSource(booleans = {false, true})
    void malformedResponseHeaderFieldFailsCall(boolean endStream) throws Exception {
        final var router = new DefaultRouter();
        try (final var backend = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            backend.setSoTimeout(2000);
            final var connection = createConnection(router, backend);
            try (final var peer = backend.accept()) {
                peer.setSoTimeout(2000);
                final var client = new Http2Client(connection, false);
                final var call = callAsync(client);

                readUntilRequestHeaders(peer);
                peer.getOutputStream().write(headersFrame(1, endStream ? 0x5 : 0x4, new Encoder(4096), ":status", "200", "X-Upper", "a"));
                peer.getOutputStream().flush();

                final var e = assertThrows(ExecutionException.class, () -> call.get(2, TimeUnit.SECONDS));
                final var cause = assertInstanceOf(MalformedHeaderException.class, e.getCause().getCause());
                assertTrue(cause.getMessage().contains("malformed"), cause.getMessage());
                assertEquals(ERROR_PROTOCOL_ERROR, readUntilFrame(peer.getInputStream(), TYPE_RST_STREAM)[3]);
            }
        } finally {
            router.stop();
        }
    }

    @Test
    void oversizedResponseHeaderFieldFailsCall() throws Exception {
        final var router = new DefaultRouter();
        try (final var backend = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            backend.setSoTimeout(2000);
            final var connection = createConnection(router, backend);
            try (final var peer = backend.accept()) {
                peer.setSoTimeout(2000);
                final var client = new Http2Client(connection, false);
                final var call = callAsync(client);

                readUntilRequestHeaders(peer);
                peer.getOutputStream().write(headersFrame(1, 0x4, new Encoder(4096), ":status", "200", "x-large", "a".repeat(9000)));
                peer.getOutputStream().flush();

                final var e = assertThrows(ExecutionException.class, () -> call.get(2, TimeUnit.SECONDS));
                final var cause = assertInstanceOf(IOException.class, e.getCause().getCause());
                assertTrue(cause.getMessage().contains("header size limit"), cause.getMessage());
                assertEquals(ERROR_CANCEL, readUntilFrame(peer.getInputStream(), TYPE_RST_STREAM)[3]);
            }
        } finally {
            router.stop();
        }
    }

    @Test
    void clientAnnouncesMaxHeaderListSize() throws Exception {
        final var router = new DefaultRouter();
        try (final var backend = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            backend.setSoTimeout(2000);
            final var connection = createConnection(router, backend);
            try (final var peer = backend.accept()) {
                peer.setSoTimeout(2000);
                new Http2Client(connection, false);

                final var in = peer.getInputStream();
                in.readNBytes(PREFACE_LENGTH);
                final var settings = ByteBuffer.wrap(readUntilFrame(in, TYPE_SETTINGS));
                final var announced = new HashMap<Integer, Integer>();
                while (settings.hasRemaining())
                    announced.put((int) settings.getShort(), settings.getInt());

                assertEquals(Http2Logic.MAX_HEADER_LIST_SIZE, announced.get(ID_SETTINGS_MAX_HEADER_LIST_SIZE));
            }
        } finally {
            router.stop();
        }
    }

    /** After an interim response, a second HEADERS frame following the body is the trailer again. */
    @Test
    void trailerAfterInterimResponse() throws Exception {
        final var router = new DefaultRouter();
        try (final var backend = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            backend.setSoTimeout(2000);
            final var connection = createConnection(router, backend);
            try (final var peer = backend.accept()) {
                peer.setSoTimeout(2000);
                final var client = new Http2Client(connection, false);
                final var call = callAsync(client);

                readUntilRequestHeaders(peer);
                final var encoder = new Encoder(4096);
                peer.getOutputStream().write(headersFrame(1, 0x4, encoder, ":status", "103"));
                peer.getOutputStream().write(headersFrame(1, 0x4, encoder, ":status", "200"));
                peer.getOutputStream().write(DATA_1_AB);
                peer.getOutputStream().write(headersFrame(1, 0x5, encoder, "x-checksum", "abc"));
                peer.getOutputStream().flush();

                final var response = call.get(2, TimeUnit.SECONDS);
                assertEquals(200, response.getStatusCode());
                assertEquals("ab", response.getBodyAsStringDecoded());
                assertEquals("abc", response.getBody().getTrailer().getFirstValue("x-checksum"));
            }
        } finally {
            router.stop();
        }
    }

    /** The body was handed over before the trailer arrived, so an oversized trailer has to fail reading it. */
    @Test
    void oversizedTrailerFailsBodyRead() throws Exception {
        final var router = new DefaultRouter();
        try (final var backend = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            backend.setSoTimeout(2000);
            final var connection = createConnection(router, backend);
            try (final var peer = backend.accept()) {
                peer.setSoTimeout(2000);
                final var client = new Http2Client(connection, false);
                final var call = callAsync(client);

                readUntilRequestHeaders(peer);
                final var encoder = new Encoder(4096);
                peer.getOutputStream().write(headersFrame(1, 0x4, encoder, ":status", "200"));
                peer.getOutputStream().write(DATA_1_AB);
                peer.getOutputStream().write(headersFrame(1, 0x5, encoder, "x-large", "a".repeat(9000)));
                peer.getOutputStream().flush();

                final var response = call.get(2, TimeUnit.SECONDS);
                final var e = assertThrows(ReadingBodyException.class, response::getBodyAsStringDecoded);
                assertTrue(e.getCause().getMessage().contains("header size limit"), e.getCause().getMessage());
            }
        } finally {
            router.stop();
        }
    }

    /** As for an oversized trailer, but the stream is reset with PROTOCOL_ERROR (RFC 9113 §8.1.1). */
    @Test
    void malformedTrailerFailsBodyRead() throws Exception {
        final var router = new DefaultRouter();
        try (final var backend = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            backend.setSoTimeout(2000);
            final var connection = createConnection(router, backend);
            try (final var peer = backend.accept()) {
                peer.setSoTimeout(2000);
                final var client = new Http2Client(connection, false);
                final var call = callAsync(client);

                readUntilRequestHeaders(peer);
                final var encoder = new Encoder(4096);
                peer.getOutputStream().write(headersFrame(1, 0x4, encoder, ":status", "200"));
                peer.getOutputStream().write(DATA_1_AB);
                peer.getOutputStream().write(headersFrame(1, 0x5, encoder, "X-Upper", "a"));
                peer.getOutputStream().flush();

                final var response = call.get(2, TimeUnit.SECONDS);
                final var e = assertThrows(ReadingBodyException.class, response::getBodyAsStringDecoded);
                assertTrue(e.getCause().getMessage().contains("malformed"), e.getCause().getMessage());
                assertEquals(ERROR_PROTOCOL_ERROR, readUntilFrame(peer.getInputStream(), TYPE_RST_STREAM)[3]);
            }
        } finally {
            router.stop();
        }
    }

    /**
     * A :status that is not exactly three digits between 100 and 599 (RFC 9110 §15) is a malformed response
     * (RFC 9113 §8.3): only its stream is reset, the connection stays usable.
     */
    @ParameterizedTest(name = ":status={0}")
    @ValueSource(strings = {"abc", "+200", "0200", "-1", "20", "000", "099", "600"})
    void invalidStatusFailsOnlyItsCall(String status) throws Exception {
        malformedResponseFailsOnlyItsCall(":status", status);
    }

    /**
     * Every response carries :status (RFC 9113 §8.3.2); a response header block without it is malformed.
     */
    @Test
    void missingStatusFailsOnlyItsCall() throws Exception {
        malformedResponseFailsOnlyItsCall("content-type", "text/plain");
    }

    /**
     * Connection-specific fields make a response malformed, as they do a request (RFC 9113 §8.2.2). A
     * transfer-encoding would otherwise decide how the response is framed when it is forwarded over HTTP/1.1.
     */
    @ParameterizedTest(name = "{0}: {1}")
    @CsvSource({"transfer-encoding, gzip", "transfer-encoding, chunked", "connection, close", "keep-alive, timeout=5",
            "proxy-connection, keep-alive", "upgrade, h2c", "te, gzip", "te, trailers"})
    void connectionSpecificResponseFieldFailsOnlyItsCall(String name, String value) throws Exception {
        malformedResponseFailsOnlyItsCall(":status", "200", name, value);
    }

    @Test
    void invalidResponseContentLengthFailsOnlyItsCall() throws Exception {
        malformedResponseFailsOnlyItsCall(":status", "200", "content-length", "abc");
    }

    @Test
    void conflictingResponseContentLengthsFailOnlyItsCall() throws Exception {
        malformedResponseFailsOnlyItsCall(":status", "200", "content-length", "1", "content-length", "2");
    }

    /** A response that ends with its headers carries no content, so it must not declare any (RFC 9113 §8.1.1). */
    @Test
    void responseDeclaringContentButEndingWithItsHeadersFailsOnlyItsCall() throws Exception {
        final var router = new DefaultRouter();
        try (final var backend = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            backend.setSoTimeout(2000);
            final var connection = createConnection(router, backend);
            try (final var peer = backend.accept()) {
                peer.setSoTimeout(2000);
                final var client = new Http2Client(connection, false);
                final var call = callAsync(client);

                readUntilRequestHeaders(peer);
                peer.getOutputStream().write(headersFrame(1, 0x5, new Encoder(4096), ":status", "200", "content-length", "2"));
                peer.getOutputStream().flush();

                final var e = assertThrows(ExecutionException.class, () -> call.get(2, TimeUnit.SECONDS));
                final var cause = assertInstanceOf(MalformedHeaderException.class, e.getCause().getCause());
                assertTrue(cause.getMessage().contains("malformed"), cause.getMessage());
                assertEquals(ERROR_PROTOCOL_ERROR, readUntilFrame(peer.getInputStream(), TYPE_RST_STREAM)[3]);
            }
        } finally {
            router.stop();
        }
    }

    /** The DATA of a response must add up to its content-length, as for a request (RFC 9113 §8.1.1). */
    @ParameterizedTest(name = "content-length: {0}")
    @ValueSource(strings = {"1", "3"})
    void responseBodyNotMatchingContentLengthFailsBodyRead(String contentLength) throws Exception {
        final var router = new DefaultRouter();
        try (final var backend = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            backend.setSoTimeout(2000);
            final var connection = createConnection(router, backend);
            try (final var peer = backend.accept()) {
                peer.setSoTimeout(2000);
                final var client = new Http2Client(connection, false);
                final var call = callAsync(client);

                readUntilRequestHeaders(peer);
                peer.getOutputStream().write(headersFrame(1, 0x4, new Encoder(4096), ":status", "200", "content-length", contentLength));
                peer.getOutputStream().write(dataFrame(1, true, "ab"));
                peer.getOutputStream().flush();

                final var response = call.get(2, TimeUnit.SECONDS);
                final var e = assertThrows(ReadingBodyException.class, response::getBodyAsStringDecoded);
                assertTrue(e.getCause().getMessage().contains("content-length"), e.getCause().getMessage());
                assertEquals(ERROR_PROTOCOL_ERROR, readUntilFrame(peer.getInputStream(), TYPE_RST_STREAM)[3]);
            }
        } finally {
            router.stop();
        }
    }

    /**
     * A trailer still in flight when its stream was reset for exceeding the content-length, processed after the frame
     * sender removed the stream. It is dropped (RFC 9113 §5.1), and a concurrent call on the connection succeeds.
     */
    @Test
    void trailerAfterResetForContentLengthDoesNotAffectConcurrentCall() throws Exception {
        final var router = new DefaultRouter();
        try (final var backend = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            backend.setSoTimeout(2000);
            final var connection = createConnection(router, backend);
            try (final var peer = backend.accept()) {
                peer.setSoTimeout(2000);
                final var client = new Http2Client(connection, false);
                final var encoder = new Encoder(4096);
                final var first = callAsync(client);
                readUntilRequestHeaders(peer);
                final var second = callAsync(client);
                readUntilFrame(peer.getInputStream(), TYPE_HEADERS);

                peer.getOutputStream().write(headersFrame(1, 0x4, encoder, ":status", "200", "content-length", "1"));
                peer.getOutputStream().write(dataFrame(1, false, "ab"));
                peer.getOutputStream().flush();
                assertThrows(ReadingBodyException.class, first.get(2, TimeUnit.SECONDS)::getBodyAsStringDecoded);
                // The frame sender removes the stream before it writes the reset
                assertEquals(ERROR_PROTOCOL_ERROR, readUntilFrame(peer.getInputStream(), TYPE_RST_STREAM)[3]);

                peer.getOutputStream().write(headersFrame(1, 0x5, encoder, "x-trailer", "a"));
                // Refers to the dynamic table entry the dropped trailer added: decodable only if that block was decoded
                peer.getOutputStream().write(headersFrame(3, 0x5, encoder, ":status", "200", "x-trailer", "a"));
                peer.getOutputStream().flush();

                final var secondResponse = second.get(2, TimeUnit.SECONDS);
                assertEquals(200, secondResponse.getStatusCode());
                assertEquals("a", secondResponse.getHeader().getFirstValue("x-trailer"));
            }
        } finally {
            router.stop();
        }
    }

    @Test
    void responseBodyMatchingContentLengthIsRead() throws Exception {
        final var router = new DefaultRouter();
        try (final var backend = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            backend.setSoTimeout(2000);
            final var connection = createConnection(router, backend);
            try (final var peer = backend.accept()) {
                peer.setSoTimeout(2000);
                final var client = new Http2Client(connection, false);
                final var call = callAsync(client);

                readUntilRequestHeaders(peer);
                peer.getOutputStream().write(headersFrame(1, 0x4, new Encoder(4096), ":status", "200", "content-length", "2"));
                peer.getOutputStream().write(dataFrame(1, true, "ab"));
                peer.getOutputStream().flush();

                assertEquals("ab", call.get(2, TimeUnit.SECONDS).getBodyAsStringDecoded());
            }
        } finally {
            router.stop();
        }
    }

    /**
     * A response starts with its HEADERS, and an interim response carries no content (RFC 9113 §8.1). DATA before the
     * final response would otherwise become part of its body, uncounted against its content-length.
     */
    @ParameterizedTest(name = "after interim response: {0}")
    @ValueSource(booleans = {false, true})
    void dataBeforeFinalResponseFailsCall(boolean afterInterimResponse) throws Exception {
        final var router = new DefaultRouter();
        try (final var backend = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            backend.setSoTimeout(2000);
            final var connection = createConnection(router, backend);
            try (final var peer = backend.accept()) {
                peer.setSoTimeout(2000);
                final var client = new Http2Client(connection, false);
                final var encoder = new Encoder(4096);
                final var call = callAsync(client);

                readUntilRequestHeaders(peer);
                if (afterInterimResponse)
                    peer.getOutputStream().write(headersFrame(1, 0x4, encoder, ":status", "103"));
                peer.getOutputStream().write(DATA_1_AB);
                peer.getOutputStream().write(headersFrame(1, 0x4, encoder, ":status", "200", "content-length", "2"));
                peer.getOutputStream().write(dataFrame(1, true, "cd"));
                peer.getOutputStream().flush();

                final var e = assertThrows(ExecutionException.class, () -> call.get(2, TimeUnit.SECONDS));
                assertInstanceOf(MalformedHeaderException.class, e.getCause().getCause());
                assertEquals(ERROR_PROTOCOL_ERROR, readUntilFrame(peer.getInputStream(), TYPE_RST_STREAM)[3]);
            }
        } finally {
            router.stop();
        }
    }

    /** A response without content must not carry any, whatever content-length it declares (RFC 9110 §6.4.1). */
    @ParameterizedTest(name = "{0} {1}")
    @CsvSource({"HEAD, 200", "GET, 304", "GET, 204"})
    void contentOnResponseWithoutContentFailsBodyRead(String method, String status) throws Exception {
        final var router = new DefaultRouter();
        try (final var backend = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            backend.setSoTimeout(2000);
            final var connection = createConnection(router, backend);
            try (final var peer = backend.accept()) {
                peer.setSoTimeout(2000);
                final var client = new Http2Client(connection, false);
                final var call = callAsync(client, get("http://localhost/").method(method).header("Host", "localhost").buildExchange());

                readUntilRequestHeaders(peer);
                peer.getOutputStream().write(headersFrame(1, 0x4, new Encoder(4096), ":status", status, "content-length", "5"));
                peer.getOutputStream().write(dataFrame(1, true, "ab"));
                peer.getOutputStream().flush();

                final var response = call.get(2, TimeUnit.SECONDS);
                assertThrows(ReadingBodyException.class, response::getBodyAsStringDecoded);
                assertEquals(ERROR_PROTOCOL_ERROR, readUntilFrame(peer.getInputStream(), TYPE_RST_STREAM)[3]);
            }
        } finally {
            router.stop();
        }
    }

    /**
     * A response to HEAD, a 204 and a 304 have no content, but may declare the content-length a GET would get
     * (RFC 9113 §8.1.1, RFC 9110 §8.6). Their DATA, if any, is empty.
     */
    @ParameterizedTest(name = "{0} {1}, endStream={2}")
    @CsvSource({"HEAD, 200, true", "HEAD, 200, false", "GET, 304, true", "GET, 304, false", "GET, 204, true"})
    void responseWithoutContentMayDeclareContentLength(String method, String status, boolean endStream) throws Exception {
        final var router = new DefaultRouter();
        try (final var backend = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            backend.setSoTimeout(2000);
            final var connection = createConnection(router, backend);
            try (final var peer = backend.accept()) {
                peer.setSoTimeout(2000);
                final var client = new Http2Client(connection, false);
                final var call = callAsync(client, get("http://localhost/").method(method).header("Host", "localhost").buildExchange());

                readUntilRequestHeaders(peer);
                peer.getOutputStream().write(headersFrame(1, endStream ? 0x5 : 0x4, new Encoder(4096), ":status", status, "content-length", "5"));
                if (!endStream)
                    peer.getOutputStream().write(dataFrame(1, true, ""));
                peer.getOutputStream().flush();

                final var response = call.get(2, TimeUnit.SECONDS);
                assertEquals(Integer.parseInt(status), response.getStatusCode());
                assertEquals("", response.getBodyAsStringDecoded());
            }
        } finally {
            router.stop();
        }
    }

    /**
     * Answers the first call with a header block of the given fields, expects it to fail with a stream reset, and
     * checks that a second call on the same connection still works.
     */
    private void malformedResponseFailsOnlyItsCall(String... namesAndValues) throws Exception {
        final var router = new DefaultRouter();
        try (final var backend = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            backend.setSoTimeout(2000);
            final var connection = createConnection(router, backend);
            try (final var peer = backend.accept()) {
                peer.setSoTimeout(2000);
                final var client = new Http2Client(connection, false);
                final var encoder = new Encoder(4096);

                final var first = callAsync(client);
                readUntilRequestHeaders(peer);
                peer.getOutputStream().write(headersFrame(1, 0x4, encoder, namesAndValues));
                peer.getOutputStream().flush();

                final var e = assertThrows(ExecutionException.class, () -> first.get(2, TimeUnit.SECONDS));
                final var cause = assertInstanceOf(MalformedHeaderException.class, e.getCause().getCause());
                assertTrue(cause.getMessage().contains("malformed"), cause.getMessage());
                assertEquals(ERROR_PROTOCOL_ERROR, readUntilFrame(peer.getInputStream(), TYPE_RST_STREAM)[3]);

                final var second = callAsync(client);
                readUntilFrame(peer.getInputStream(), TYPE_HEADERS);
                peer.getOutputStream().write(headersFrame(3, 0x5, encoder, ":status", "200"));
                peer.getOutputStream().flush();

                assertEquals(200, second.get(2, TimeUnit.SECONDS).getStatusCode());
            }
        } finally {
            router.stop();
        }
    }

    /** Padding (RFC 9113 §6.1, §6.2) is not part of the content, also with a pad length of 128 or more. */
    @Test
    void paddedFramesAreUnpadded() throws Exception {
        final var router = new DefaultRouter();
        try (final var backend = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            backend.setSoTimeout(2000);
            final var connection = createConnection(router, backend);
            try (final var peer = backend.accept()) {
                peer.setSoTimeout(2000);
                final var client = new Http2Client(connection, false);
                final var call = callAsync(client);

                readUntilRequestHeaders(peer);
                // HEADERS with END_HEADERS and PADDED, block ":status: 200"
                peer.getOutputStream().write(paddedFrame(TYPE_HEADERS, 0x4 | 0x8, new byte[]{(byte) 0x88}, 200));
                // DATA with END_STREAM and PADDED
                peer.getOutputStream().write(paddedFrame(TYPE_DATA, 0x1 | 0x8, "ab".getBytes(US_ASCII), 200));
                peer.getOutputStream().flush();

                final var response = call.get(2, TimeUnit.SECONDS);
                assertEquals(200, response.getStatusCode());
                assertEquals("ab", response.getBodyAsStringDecoded());
            }
        } finally {
            router.stop();
        }
    }

    /** Builds a frame on stream 1 whose payload is the pad length, the content and the padding. */
    private static byte[] paddedFrame(int type, int flags, byte[] content, int padLength) {
        final var length = 1 + content.length + padLength;
        final var frame = new ByteArrayOutputStream();
        frame.writeBytes(new byte[]{(byte) (length >>> 16), (byte) (length >>> 8), (byte) length, (byte) type, (byte) flags, 0, 0, 0, 1});
        frame.write(padLength);
        frame.writeBytes(content);
        frame.writeBytes(new byte[padLength]);
        return frame.toByteArray();
    }

    /**
     * Frames the peer sends for a stream that is already closed (and therefore removed) must neither
     * break the connection nor be mistaken for frames on an idle stream.
     */
    @Test
    void framesOnClosedStreamAreIgnored() throws Exception {
        final var router = new DefaultRouter();
        try (final var backend = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            backend.setSoTimeout(2000);
            final var connection = createConnection(router, backend);
            try (final var peer = backend.accept()) {
                peer.setSoTimeout(2000);
                final var client = new Http2Client(connection, false);
                final var first = callAsync(client);
                readUntilRequestHeaders(peer);
                peer.getOutputStream().write(RESPONSE_HEADERS_200_END_STREAM);
                peer.getOutputStream().flush();
                assertEquals(200, first.get(2, TimeUnit.SECONDS).getStatusCode());
                awaitIdle(client);

                peer.getOutputStream().write(WINDOW_UPDATE_1);
                peer.getOutputStream().write(RST_STREAM_1_REFUSED_STREAM);
                peer.getOutputStream().write(DATA_1_AB);
                peer.getOutputStream().flush();

                final var second = callAsync(client);
                readUntilFrame(peer.getInputStream(), TYPE_HEADERS);
                peer.getOutputStream().write(RESPONSE_HEADERS_200_END_STREAM_3);
                peer.getOutputStream().flush();
                assertEquals(200, second.get(2, TimeUnit.SECONDS).getStatusCode());
            }
        } finally {
            router.stop();
        }
    }

    /**
     * HEADERS for a stream we reset, here a trailer of a call that was cancelled because its body failed, are ignored
     * (RFC 9113 §5.1): the backend may have sent them before it received the reset. They do not close the connection,
     * which other calls may share.
     */
    @Test
    void headersOnStreamWeResetAreIgnored() throws Exception {
        final var router = new DefaultRouter();
        try (final var backend = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            backend.setSoTimeout(2000);
            final var connection = createConnection(router, backend);
            try (final var peer = backend.accept()) {
                peer.setSoTimeout(2000);
                final var client = new Http2Client(connection, false);
                final var first = callAsync(client);
                readUntilRequestHeaders(peer);
                peer.getOutputStream().write(RESPONSE_HEADERS_200);
                peer.getOutputStream().write(DATA_1_AB);
                peer.getOutputStream().flush();
                final var response = first.get(2, TimeUnit.SECONDS);
                assertThrows(ReadingBodyException.class, () -> {
                    response.getBody().readUpTo(1);
                    response.getBody().getContent();
                });
                assertEquals(ERROR_CANCEL, readUntilFrame(peer.getInputStream(), TYPE_RST_STREAM)[3]);

                peer.getOutputStream().write(RESPONSE_HEADERS_200_END_STREAM);
                peer.getOutputStream().flush();

                final var second = callAsync(client);
                readUntilFrame(peer.getInputStream(), TYPE_HEADERS);
                peer.getOutputStream().write(RESPONSE_HEADERS_200_END_STREAM_3);
                peer.getOutputStream().flush();
                assertEquals(200, second.get(2, TimeUnit.SECONDS).getStatusCode());
            }
        } finally {
            router.stop();
        }
    }

    /**
     * A response body that fails, here because it exceeds the length the caller reads, cancels its stream. Otherwise
     * the backend keeps sending it, and it counts against the backend's concurrent stream limit on the connection.
     */
    @Test
    void failingResponseBodyCancelsStream() throws Exception {
        final var router = new DefaultRouter();
        try (final var backend = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            backend.setSoTimeout(2000);
            final var connection = createConnection(router, backend);
            try (final var peer = backend.accept()) {
                peer.setSoTimeout(2000);
                final var client = new Http2Client(connection, false);
                final var call = callAsync(client);
                readUntilRequestHeaders(peer);
                peer.getOutputStream().write(RESPONSE_HEADERS_200);
                peer.getOutputStream().write(DATA_1_AB);
                peer.getOutputStream().flush();
                final var response = call.get(2, TimeUnit.SECONDS);

                assertThrows(ReadingBodyException.class, () -> {
                    response.getBody().readUpTo(1);
                    response.getBody().getContent();
                });

                assertEquals(ERROR_CANCEL, readUntilFrame(peer.getInputStream(), TYPE_RST_STREAM)[3]);
            }
        } finally {
            router.stop();
        }
    }

    /**
     * A trailer whose header block is still being read when the call is cancelled, here because its body fails: the
     * cancel closes the stream and detaches the response. The rest of the block is dropped (RFC 9113 §5.1), and the
     * connection stays usable for other calls.
     */
    @Test
    void trailerOfStreamCancelledWhileItsBlockIsReadIsIgnored() throws Exception {
        final var router = new DefaultRouter();
        try (final var backend = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            backend.setSoTimeout(2000);
            final var connection = createConnection(router, backend);
            try (final var peer = backend.accept()) {
                peer.setSoTimeout(2000);
                final var client = new Http2Client(connection, false);
                final var encoder = new Encoder(4096);
                final var call = callAsync(client);
                readUntilRequestHeaders(peer);
                peer.getOutputStream().write(RESPONSE_HEADERS_200);
                peer.getOutputStream().write(DATA_1_AB);
                // The trailer without END_HEADERS: the receiver waits for its CONTINUATION
                peer.getOutputStream().write(headersFrame(1, 0x1, encoder, "x-trailer", "a"));
                peer.getOutputStream().flush();
                final var response = call.get(2, TimeUnit.SECONDS);

                assertThrows(ReadingBodyException.class, () -> {
                    response.getBody().readUpTo(1);
                    response.getBody().getContent();
                });
                assertEquals(ERROR_CANCEL, readUntilFrame(peer.getInputStream(), TYPE_RST_STREAM)[3]);
                peer.getOutputStream().write(CONTINUATION_1_END_HEADERS);
                peer.getOutputStream().flush();

                final var second = callAsync(client);
                readUntilFrame(peer.getInputStream(), TYPE_HEADERS);
                // Refers to the dynamic table entry the dropped trailer added: decodable only if that block was decoded
                peer.getOutputStream().write(headersFrame(3, 0x5, encoder, ":status", "200", "x-trailer", "a"));
                peer.getOutputStream().flush();
                final var secondResponse = second.get(2, TimeUnit.SECONDS);
                assertEquals(200, secondResponse.getStatusCode());
                assertEquals("a", secondResponse.getHeader().getFirstValue("x-trailer"));
            }
        } finally {
            router.stop();
        }
    }

    /**
     * PRIORITY may be sent for an idle stream (RFC 9113 §5.1). That must not create a stream which never
     * closes: it would count against the concurrent stream limit and keep the connection from becoming idle.
     */
    @Test
    void priorityForIdleStreamDoesNotKeepConnectionBusy() throws Exception {
        final var router = new DefaultRouter();
        try (final var backend = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            backend.setSoTimeout(2000);
            final var connection = createConnection(router, backend);
            try (final var peer = backend.accept()) {
                peer.setSoTimeout(2000);
                peer.getOutputStream().write(SETTINGS_MAX_CONCURRENT_STREAMS_1);
                peer.getOutputStream().write(PRIORITY_5);
                peer.getOutputStream().flush();
                final var client = new Http2Client(connection, false);

                // The response arrives after the PRIORITY frame, so the client has processed it by then.
                assertTrue(client.reserveStream());
                final var call = callAsync(client);
                readUntilRequestHeaders(peer);
                peer.getOutputStream().write(RESPONSE_HEADERS_200_END_STREAM);
                peer.getOutputStream().flush();
                assertEquals(200, call.get(2, TimeUnit.SECONDS).getStatusCode());

                awaitIdle(client);
                assertTrue(client.reserveStream());
            }
        } finally {
            router.stop();
        }
    }

    @Test
    void peerDisconnectDuringResponseBodyFailsBodyRead() throws Exception {
        assertResponseBodyReadFails(Socket::close);
    }

    @Test
    void peerResetDuringResponseBodyFailsBodyRead() throws Exception {
        assertResponseBodyReadFails(peer -> {
            peer.getOutputStream().write(RST_STREAM_1_REFUSED_STREAM);
            peer.getOutputStream().flush();
        });
    }

    @Test
    void failureAfterResponseKeepsResponse() throws Exception {
        final var info = new Http2Client.ResponseInfo();
        final var response = Response.ok().build();
        info.complete(response);
        info.fail(new IOException("closed"));
        assertSame(response, info.await());
    }

    @Test
    void responseAfterFailureKeepsFailure() {
        final var info = new Http2Client.ResponseInfo();
        info.fail(new IOException("closed"));
        info.complete(Response.ok().build());
        assertThrows(IOException.class, info::await);
    }

    private static Connection createConnection(DefaultRouter router, ServerSocket backend) throws IOException {
        final var config = new HttpClientConfiguration();
        config.getConnection().setKeepAliveTimeout(60_000);
        return router.getHttpClientFactory().createClient(config).getConnectionFactory()
                .getConnectionManager().getConnection(
                        backend.getInetAddress().getHostAddress(), backend.getLocalPort(), null, null, 2000);
    }

    private static CompletableFuture<Response> callAsync(Http2Client client) throws URISyntaxException {
        return callAsync(client, get("http://localhost/").header("Host", "localhost").buildExchange());
    }

    private static CompletableFuture<Response> callAsync(Http2Client client, Exchange exc) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                return client.doCall(exc, false);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
    }

    /**
     * Reads frames until the request HEADERS frame arrives. The client registers a call before sending
     * its HEADERS, so from then on the call is pending and must be ended by a close or a response.
     */
    private static void readUntilRequestHeaders(Socket peer) throws IOException {
        final var in = peer.getInputStream();
        in.readNBytes(PREFACE_LENGTH);
        readUntilFrame(in, TYPE_HEADERS);
    }

    /** Reads frames until the request's END_STREAM arrives. The client queues it after writing the request body. */
    private static void readUntilRequestEnd(Socket peer) throws IOException {
        final var in = peer.getInputStream();
        in.readNBytes(PREFACE_LENGTH);
        while (true) {
            final var header = in.readNBytes(9);
            if (header.length < 9)
                throw new EOFException("Connection closed before the request ended");
            in.readNBytes(((header[0] & 0xff) << 16) | ((header[1] & 0xff) << 8) | (header[2] & 0xff));
            if ((header[3] == TYPE_DATA || header[3] == TYPE_HEADERS) && (header[4] & FLAG_END_STREAM) != 0)
                return;
        }
    }

    /** Skips frames until one of the given type arrives and returns its payload. */
    private static byte[] readUntilFrame(InputStream in, int type) throws IOException {
        while (true) {
            final var header = in.readNBytes(9);
            if (header.length < 9)
                throw new EOFException("Connection closed before a frame of type %d arrived".formatted(type));
            final var payload = in.readNBytes(((header[0] & 0xff) << 16) | ((header[1] & 0xff) << 8) | (header[2] & 0xff));
            if (header[3] == type)
                return payload;
        }
    }

    /** Reads DATA frames until the given number of payload bytes has arrived. */
    private static void readDataBytes(InputStream in, int length) throws IOException {
        var received = 0;
        while (received < length)
            received += readUntilFrame(in, TYPE_DATA).length;
    }

    /** GOAWAY frame with the given last-stream-id and NO_ERROR. */
    private static byte[] goaway(int lastStreamId) {
        return new byte[]{0, 0, 8, TYPE_GOAWAY, 0, 0, 0, 0, 0,
                (byte) (lastStreamId >>> 24), (byte) (lastStreamId >>> 16), (byte) (lastStreamId >>> 8), (byte) lastStreamId, 0, 0, 0, 0};
    }

    /** Builds a HEADERS frame whose header block holds the given name/value pairs. */
    private static byte[] headersFrame(int streamId, int flags, Encoder encoder, String... namesAndValues) throws IOException {
        final var block = new ByteArrayOutputStream();
        for (var i = 0; i < namesAndValues.length; i += 2)
            encoder.encodeHeader(block, namesAndValues[i].getBytes(US_ASCII), namesAndValues[i + 1].getBytes(US_ASCII), false);
        final var frame = new ByteArrayOutputStream();
        frame.write(new byte[]{(byte) (block.size() >>> 16), (byte) (block.size() >>> 8), (byte) block.size(), TYPE_HEADERS, (byte) flags,
                (byte) (streamId >>> 24), (byte) (streamId >>> 16), (byte) (streamId >>> 8), (byte) streamId});
        block.writeTo(frame);
        return frame.toByteArray();
    }

    private static byte[] dataFrame(int streamId, boolean endStream, String payload) {
        final var bytes = payload.getBytes(US_ASCII);
        final var frame = ByteBuffer.allocate(9 + bytes.length);
        frame.put(new byte[]{(byte) (bytes.length >>> 16), (byte) (bytes.length >>> 8), (byte) bytes.length, TYPE_DATA,
                (byte) (endStream ? FLAG_END_STREAM : 0), (byte) (streamId >>> 24), (byte) (streamId >>> 16), (byte) (streamId >>> 8), (byte) streamId});
        frame.put(bytes);
        return frame.array();
    }

    private static void awaitIdle(Http2Client client) throws InterruptedException {
        final var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (!client.isIdle()) {
            if (System.nanoTime() > deadline)
                fail("Stream was not closed after the response");
            Thread.sleep(10);
        }
    }

    private interface PeerAction {
        void run(Socket peer) throws Exception;
    }

    /**
     * The response headers arrive and part of the body, then the stream ends without END_STREAM.
     * Reading the rest of the body has to fail instead of waiting forever.
     */
    private static void assertResponseBodyReadFails(PeerAction endOfStream) throws Exception {
        final var router = new DefaultRouter();
        try (final var backend = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            backend.setSoTimeout(2000);
            final var connection = createConnection(router, backend);
            try (final var peer = backend.accept()) {
                peer.setSoTimeout(2000);
                final var client = new Http2Client(connection, false);
                final var call = callAsync(client);

                readUntilRequestHeaders(peer);
                peer.getOutputStream().write(RESPONSE_HEADERS_200);
                peer.getOutputStream().write(DATA_1_AB);
                peer.getOutputStream().flush();
                final var response = call.get(2, TimeUnit.SECONDS);
                endOfStream.run(peer);

                // A daemon thread, so a body read that hangs does not keep the test JVM alive.
                final var read = new CompletableFuture<String>();
                final var reader = new Thread(() -> {
                    try {
                        read.complete(response.getBodyAsStringDecoded());
                    } catch (Throwable t) {
                        read.completeExceptionally(t);
                    }
                });
                reader.setDaemon(true);
                reader.start();

                assertThrows(ExecutionException.class, () -> read.get(5, TimeUnit.SECONDS));
            }
        } finally {
            router.stop();
        }
    }

    private interface Termination {
        void terminate(Http2Client client, Socket peer) throws Exception;
    }

    private static IOException assertPendingCallFails(Termination termination) throws Exception {
        final var router = new DefaultRouter();
        try (final var backend = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            backend.setSoTimeout(2000);
            final var connection = createConnection(router, backend);
            // The peer accepts but never answers, so the call can only end through the termination.
            try (final var peer = backend.accept()) {
                peer.setSoTimeout(2000);
                final var client = new Http2Client(connection, false);
                final var call = callAsync(client);

                // Terminate only once the call waits for the response, so the test covers failing it rather than
                // rejecting a call that starts after the close, or failing the upload of its (empty) request body.
                readUntilRequestEnd(peer);
                termination.terminate(client, peer);

                final var e = assertThrows(ExecutionException.class, () -> call.get(2, TimeUnit.SECONDS));
                return assertInstanceOf(IOException.class, e.getCause().getCause());
            }
        } finally {
            router.stop();
        }
    }

    private static Throwable assertBlockedUploadFails(Termination termination) throws Exception {
        return blockedUpload(termination, call -> assertThrows(ExecutionException.class, () -> call.get(2, TimeUnit.SECONDS)).getCause().getCause());
    }

    private interface Outcome<T> {
        T of(CompletableFuture<Response> call) throws Exception;
    }

    private static <T> T blockedUpload(Termination termination, Outcome<T> outcome) throws Exception {
        final var router = new DefaultRouter();
        try (final var backend = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            backend.setSoTimeout(2000);
            final var connection = createConnection(router, backend);
            try (final var peer = backend.accept()) {
                peer.setSoTimeout(2000);
                final var client = new Http2Client(connection, false);
                // The peer never grants more window, so the upload blocks once the initial window is used up.
                final var body = new byte[2 * INITIAL_WINDOW_SIZE];
                final var call = callAsync(client, post("http://localhost/").header("Host", "localhost").body(body).buildExchange());

                final var in = peer.getInputStream();
                in.readNBytes(PREFACE_LENGTH);
                // Full frames only: the client reserves window per frame, so the frame that no longer fits blocks.
                readDataBytes(in, INITIAL_WINDOW_SIZE / MAX_FRAME_SIZE * MAX_FRAME_SIZE);
                termination.terminate(client, peer);

                return outcome.of(call);
            }
        } finally {
            router.stop();
        }
    }
}
