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

import com.predic8.membrane.core.http.*;
import com.predic8.membrane.core.transport.http2.frame.DataFrame;
import com.predic8.membrane.core.transport.http2.frame.FatalConnectionException;
import com.predic8.membrane.core.transport.http2.frame.Frame;
import com.twitter.hpack.Encoder;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;

import static com.predic8.membrane.core.http.BodyCollectingMessageObserver.Strategy.ERROR;
import static com.predic8.membrane.core.transport.http2.frame.DataFrame.FLAG_END_STREAM;
import static com.predic8.membrane.core.transport.http2.frame.Frame.TYPE_DATA;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class StreamInfoTest {

    // null sender is safe: the stream never reaches the CLOSED state
    private final StreamInfo streamInfo = new StreamInfo(1, null, new Settings(), new Settings());

    @Test
    void abortFailsBodyReadAfterReceivedData() throws Exception {
        final var body = streamInfo.createBody();
        final var data = new Frame();
        data.fill(TYPE_DATA, 0, 1, "ab".getBytes(), 0, 2);
        streamInfo.receivedDataFrame(data.asData());
        final var cause = new IOException("connection closed");

        streamInfo.abortReceiving(cause);

        final var e = assertThrows(ReadingBodyException.class, body::read);
        assertSame(cause, e.getCause());
    }

    /**
     * A streamed body is not retained, so exchange stores record what their observer collected from
     * the chunks passed to it, as for {@code Body} and {@code ChunkedBody}.
     */
    @Test
    void streamedBodyIsPassedToObservers() throws Exception {
        final var body = streamInfo.createBody();
        final var observer = new CollectingObserver();
        body.addObserver(observer);
        receiveData("Ice ", false);
        receiveData("cream", true);

        final var out = new ByteArrayOutputStream();
        body.write(new PlainBodyTransferer(out), false);

        assertEquals("Ice cream", out.toString(UTF_8));
        assertEquals("Ice cream", observer.collected);
    }

    /**
     * A discarded body is read to its end, so the stream completes, but not into memory: it can be of any size. The
     * observers still get its chunks.
     */
    @Test
    void discardedBodyIsDrainedWithoutBeingRetained() throws Exception {
        final var body = streamInfo.createBody();
        final var observer = new CollectingObserver();
        body.addObserver(observer);
        receiveData("Ice ", false);
        receiveData("cream", true);

        body.discard();

        assertTrue(body.isRead());
        assertEquals("Ice cream", observer.collected);
        assertThrows(IllegalStateException.class, body::getContent);
    }

    /**
     * Observers get the chunks of a body that is read, too, as from {@code Body} and {@code ChunkedBody}.
     */
    @Test
    void readBodyIsPassedToObservers() throws Exception {
        final var body = streamInfo.createBody();
        final var chunks = new StringBuilder();
        body.addObserver(new AbstractMessageObserver() {
            @Override
            public void bodyChunk(Chunk chunk) {
                chunks.append(new String(chunk.content(), 0, chunk.getLength(), UTF_8));
            }

            @Override
            public void bodyChunk(byte[] buffer, int offset, int length) {
                chunks.append(new String(buffer, offset, length, UTF_8));
            }
        });
        receiveData("Ice ", false);
        receiveData("cream", true);

        body.read();

        assertEquals("Ice cream", new String(body.getContent(), UTF_8));
        assertEquals("Ice cream", chunks.toString());
    }

    @Test
    void interruptFailsBodyRead() {
        final var body = streamInfo.createBody();
        Thread.currentThread().interrupt();
        try {
            final var e = assertThrows(ReadingBodyException.class, body::read);
            assertInstanceOf(InterruptedIOException.class, e.getCause());
        } finally {
            Thread.interrupted();
        }
    }

    /** Nothing reads past the abort, so DATA still in flight would only take up memory until the stream is removed. */
    @Test
    void dataReceivedAfterAbortIsNotQueued() throws Exception {
        streamInfo.abortReceiving(new IOException("body rejected"));
        final var data = new Frame();
        data.fill(TYPE_DATA, 0, 1, "ab".getBytes(), 0, 2);

        streamInfo.receivedDataFrame(data.asData());

        assertEquals(1, streamInfo.getReceivedDataFramesQueued(), "Only the abort marker is queued.");
    }

    @Test
    void refusedStreamFailsBodyRead() {
        final var body = streamInfo.createBody();
        final var cause = new IOException("refused");

        streamInfo.refuse(cause);

        assertTrue(streamInfo.isRefused());
        assertSame(cause, assertThrows(ReadingBodyException.class, body::read).getCause());
    }

    /**
     * DATA beyond the content-length resets the stream, so the body never yields more than it declares.
     */
    @Test
    void bodyDeclaresTheContentLength() {
        streamInfo.expectContentLength(4);

        assertEquals(4, streamInfo.createBody().getDeclaredLength());
    }

    @Test
    void bodyWithoutContentLengthDeclaresNoLength() {
        assertEquals(-1, streamInfo.createBody().getDeclaredLength());
    }

    @Test
    void withoutContentLengthAnyBodyIsKept() {
        assertTrue(streamInfo.keepsContentLength(100, true));
    }

    @Test
    void bodyAsLongAsContentLengthIsKept() {
        streamInfo.expectContentLength(4);

        assertTrue(streamInfo.keepsContentLength(2, false));
        assertTrue(streamInfo.keepsContentLength(2, true));
    }

    @Test
    void longerBodyIsNotKeptBeforeItEnds() {
        streamInfo.expectContentLength(4);

        assertTrue(streamInfo.keepsContentLength(4, false));
        assertFalse(streamInfo.keepsContentLength(1, false));
    }

    @Test
    void shorterBodyIsNotKept() {
        streamInfo.expectContentLength(4);

        assertFalse(streamInfo.keepsContentLength(3, true));
    }

    @Test
    void violationIsReportedOnce() {
        streamInfo.expectContentLength(1);

        assertFalse(streamInfo.keepsContentLength(2, false));
        assertTrue(streamInfo.keepsContentLength(2, true));
    }

    /**
     * The receiver may have looked the stream up just before the frame sender closed it with RST_STREAM after our
     * END_STREAM. HEADERS still in flight, e.g. request trailers, are ignored then (RFC 9113 §5.1), not a connection error.
     */
    @Test
    void headersAfterOurResetAfterEndStreamAreIgnored() throws Exception {
        final var stream = openStreamWithSender();
        stream.resetPeerAfterEndStream();
        stream.sendEndStream();
        assertTrue(stream.closeForResetAfterEndStream());

        assertFalse(stream.receivedHeaders());
        assertNull(stream.getMessage());
    }

    /**
     * A stream error found while the frame sender writes our END_STREAM, e.g. a malformed request trailer: its queued
     * RST_STREAM, e.g. PROTOCOL_ERROR (RFC 9113 §8.1.1), is written instead of RST_STREAM(NO_ERROR). Closing the stream
     * would have the frame sender drop it.
     */
    @Test
    void streamErrorTakesPrecedenceOverResetAfterEndStream() throws Exception {
        final var stream = openStreamWithSender();
        stream.resetPeerAfterEndStream();
        stream.resetForStreamError();
        stream.sendEndStream();

        assertFalse(stream.closeForResetAfterEndStream());
        assertFalse(stream.isClosed());
    }

    /**
     * The receiver may have looked the stream up just before the frame sender closed it with RST_STREAM(CANCEL), e.g.
     * because the response body failed. HEADERS still in flight, e.g. response trailers, are ignored then (RFC 9113
     * §5.1), not a connection error that ends the other calls on the connection.
     */
    @Test
    void headersAfterOurResetAreIgnored() throws Exception {
        final var stream = openStreamWithSender();
        stream.sendRstStream();

        assertFalse(stream.receivedHeaders());
    }

    /**
     * The END_STREAM of the last DATA frame is recorded before the body reader gets the frame. Otherwise a fast response
     * finds the client's side still open, and the stream is reset with NO_ERROR although the request is complete.
     */
    @Test
    void endStreamIsRecordedBeforeTheLastDataIsAvailable() throws Exception {
        final var stream = openStreamWithSender();
        final var receiver = new Thread(() -> {
            try {
                stream.receivedDataFrame(data("ab", true));
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        });
        // Recording END_STREAM needs the monitor, so the receiver stops there
        synchronized (stream) {
            receiver.start();
            final var deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
            while (receiver.getState() != Thread.State.BLOCKED && System.nanoTime() < deadline)
                Thread.sleep(5);
            assertEquals(Thread.State.BLOCKED, receiver.getState());
            assertEquals(0, stream.getReceivedDataFramesQueued(), "The last DATA is not available yet.");
        }
        receiver.join(10_000);

        assertEquals(1, stream.getReceivedDataFramesQueued());
        assertEquals(StreamState.HALF_CLOSED_REMOTE, stream.getState());
    }

    /**
     * The stream closed by our reset is forgotten, so not even closing the connection would wake a reader of the rest of
     * the request body: the reset has to end the body.
     */
    @Test
    void resetAfterEndStreamFailsBodyReadAfterReceivedData() throws Exception {
        final var stream = openStreamWithSender();
        final var body = stream.createBody();
        stream.receivedDataFrame(data("ab", false));
        stream.resetPeerAfterEndStream();
        stream.sendEndStream();
        assertTrue(stream.closeForResetAfterEndStream());

        assertEquals("ab", new String(stream.removeDataFrame().getContent(), UTF_8), "DATA received before stays readable.");
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> assertThrows(ReadingBodyException.class, body::read));
    }

    /** The receiver may have got the message just before the frame sender closed the stream with RST_STREAM. */
    @Test
    void trailerAfterOurResetIsIgnored() throws Exception {
        final var stream = openStreamWithSender();
        final var request = new Request();
        request.setBody(stream.createBody());
        stream.sendRstStream();

        stream.receivedTrailer(request, new Header());

        assertFalse(request.getBody().hasTrailer());
    }

    /** The frame sender may write our END_STREAM right after the trailer was accepted: the request is complete then. */
    @Test
    void trailerEndsTheRequestBeforeOurReset() throws Exception {
        final var stream = openStreamWithSender();
        final var request = new Request();
        final var body = stream.createBody();
        request.setBody(body);
        stream.resetPeerAfterEndStream();
        stream.receivedDataFrame(data("ab", false));
        stream.sendEndStream();
        final var trailer = new Header();
        trailer.add("x-checksum", "1");

        stream.receivedTrailer(request, trailer);

        assertFalse(stream.closeForResetAfterEndStream(), "No RST_STREAM(NO_ERROR) for a complete request.");
        assertTimeoutPreemptively(Duration.ofSeconds(10), body::read);
        assertEquals("ab", new String(body.getContent(), UTF_8));
        assertEquals("1", body.getTrailer().getFirstValue("x-checksum"));
    }

    private static DataFrame data(String content, boolean endStream) {
        final var frame = new Frame();
        frame.fill(TYPE_DATA, endStream ? FLAG_END_STREAM : 0, 1, content.getBytes(UTF_8), 0, content.length());
        return frame.asData();
    }

    /** On a stream closed by both END_STREAMs, HEADERS stay a connection error. */
    @Test
    void headersOnStreamClosedNormallyAreAConnectionError() throws Exception {
        final var stream = openStreamWithSender();
        stream.sendEndStream();
        stream.receivedEndStream(true);

        assertThrows(FatalConnectionException.class, stream::receivedHeaders);
    }

    @Test
    void errorStrategyRejectionDuringWriteStreamedMarksBodyFailed() throws Exception {
        final var body = streamInfo.createBody();
        final var observer = new CollectingObserver(ERROR, 5);
        body.addObserver(observer);
        receiveData("012345", true);

        assertThrows(RuntimeException.class, () -> body.write(new PlainBodyTransferer(new ByteArrayOutputStream()), false));
        assertTrue(body.hasFailed());
        assertFalse(body.isRead());
        assertTrue(observer.failed);
    }

    @Test
    void writingBodyExceptionDuringWriteStreamedDoesNotMarkBodyFailed() throws Exception {
        final var body = streamInfo.createBody();
        final var observer = new CollectingObserver(ERROR, 5);
        body.addObserver(observer);
        receiveData("012345", true);
        final var failingOut = new OutputStream() {
            @Override
            public void write(int b) throws IOException {
                throw new IOException("sink closed");
            }
        };

        assertThrows(WritingBodyException.class, () -> body.write(new PlainBodyTransferer(failingOut), false));
        assertFalse(body.hasFailed());
        assertFalse(observer.failed);
    }

    /** A stream that received request HEADERS without END_STREAM. */
    private static StreamInfo openStreamWithSender() throws IOException {
        final var settings = new Settings();
        final var streams = new ConcurrentHashMap<Integer, StreamInfo>();
        final var sender = new FrameSender(new ByteArrayOutputStream(), new Encoder(4096), settings, streams, "test");
        final var stream = new StreamInfo(1, sender, settings, settings);
        streams.put(1, stream);
        assertTrue(stream.receivedHeaders());
        stream.setMessage(new Request());
        return stream;
    }

    private void receiveData(String data, boolean endStream) throws IOException {
        final var frame = new Frame();
        final var bytes = data.getBytes(UTF_8);
        frame.fill(TYPE_DATA, endStream ? FLAG_END_STREAM : 0, 1, bytes, 0, bytes.length);
        streamInfo.receivedDataFrame(frame.asData());
    }

    private static class CollectingObserver extends BodyCollectingMessageObserver {

        String collected;
        boolean failed;

        CollectingObserver() {
            this(ERROR, -1);
        }

        CollectingObserver(Strategy strategy, long limit) {
            super(strategy, limit);
        }

        @Override
        public void bodyRequested(AbstractBody body) {
        }

        @Override
        public void bodyComplete(AbstractBody body) {
            collected = new String(getBody(body).getContent(), UTF_8);
        }

        @Override
        public void bodyFailed(ReadingBodyException e) {
            failed = true;
        }
    }
}
