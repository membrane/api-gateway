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

package com.predic8.membrane.core.http;

import org.junit.jupiter.api.*;
import org.junit.jupiter.params.*;
import org.junit.jupiter.params.provider.*;

import java.io.*;

import static com.predic8.membrane.core.http.BodyCollectingMessageObserver.Strategy.*;
import static java.nio.charset.StandardCharsets.*;
import static org.junit.jupiter.api.Assertions.*;

class BodyCollectingMessageObserverTest {

    private static final String CONTENT = "{\"name\":\"Ice cream\"}";

    @Test
    void readBody() {
        final var body = body();
        final var observer = observe(body);
        body.read();
        assertEquals(CONTENT, observer.collected);
    }

    @Test
    void streamedBody() {
        final var body = body();
        final var observer = observe(body);
        body.write(new PlainBodyTransferer(new ByteArrayOutputStream()), false);
        assertEquals(CONTENT, observer.collected);
    }

    /**
     * A body nobody read, e.g. of a request the gateway answered itself, is discarded at the end of
     * the exchange. The observer still gets the content.
     */
    @Test
    void discardedBody() {
        final var body = body();
        final var observer = observe(body);
        body.discard();
        assertEquals(CONTENT, observer.collected);
    }

    @Test
    void discardedChunkedBody() {
        final var body = new ChunkedBody(new ByteArrayInputStream("%x\r\n%s\r\n0\r\n\r\n".formatted(CONTENT.length(), CONTENT).getBytes(UTF_8)));
        final var observer = observe(body);
        body.discard();
        assertEquals(CONTENT, observer.collected);
    }

    /**
     * A body read part-way through its stream is discarded from where the reading stopped. The observer
     * gets the chunks read before and the ones dropped by the discard.
     */
    @Test
    void chunkedBodyDiscardedAfterPartialRead() throws IOException {
        final var first = CONTENT.substring(0, 8);
        final var second = CONTENT.substring(8);
        final var in = new ByteArrayInputStream("%x\r\n%s\r\n%x\r\n%s\r\n0\r\n\r\nNEXT".formatted(
                first.length(), first, second.length(), second).getBytes(UTF_8));
        final var body = new ChunkedBody(in);
        final var observer = observe(body);

        assertEquals(CONTENT.charAt(0), body.getContentAsStream().read());
        assertNull(observer.collected);
        body.discard();

        assertEquals(CONTENT, observer.collected);
        assertEquals("NEXT", new String(in.readAllBytes(), UTF_8), "the next message must stay in the stream");
    }

    /**
     * {@code limitedMemoryExchangeStore} evicts by the estimated heap size, which counts only read
     * bodies. The content collected from a discarded body is held in memory, so it must be counted.
     */
    @Test
    void snapshotOfDiscardedBodyCountsCollectedContent() {
        final var request = new Request();
        request.setBody(body());
        final Request snapshot = request.createSnapshot(() -> {}, ERROR, -1);
        final var sizeWithoutBody = snapshot.estimateHeapSize();
        request.getBody().discard();
        assertEquals(sizeWithoutBody + CONTENT.length(), snapshot.estimateHeapSize());
    }

    @Test
    void snapshotOfStreamedBodyCountsCollectedContent() {
        final var request = new Request();
        request.setBody(body());
        final Request snapshot = request.createSnapshot(() -> {}, ERROR, -1);
        final var sizeWithoutBody = snapshot.estimateHeapSize();
        request.getBody().write(new PlainBodyTransferer(new ByteArrayOutputStream()), false);
        assertEquals(sizeWithoutBody + CONTENT.length(), snapshot.estimateHeapSize());
    }

    /**
     * The body rebuilt from the collected chunks shares them instead of copying them, so a snapshot
     * holds its content in memory once, as counted by the estimated heap size.
     */
    @Test
    void collectedBodySharesCollectedChunks() {
        final var discarded = body();
        discarded.discard();
        final var observer = new CollectingObserver();
        final var chunk = new Chunk(CONTENT.getBytes(UTF_8));
        observer.bodyChunk(chunk);

        final var collected = observer.getBody(discarded);

        assertTrue(collected.isRead());
        assertSame(chunk, collected.chunks.getFirst());
        assertEquals(CONTENT, new String(collected.getContent(), UTF_8));
    }

    @Test
    void errorStrategyThrowsWhenSingleChunkExceedsLimit() {
        final var observer = new BodyCollectingMessageObserver(ERROR, 5) {
            @Override
            public void bodyRequested(AbstractBody body) {
            }

            @Override
            public void bodyComplete(AbstractBody body) {
            }
        };

        assertThrows(RuntimeException.class, () -> observer.bodyChunk(new Chunk("0123456789".getBytes(UTF_8))));
    }

    @Test
    void truncateStrategyCapsCollectedBodyAtLimitAcrossChunkBoundary() {
        final var discarded = body();
        discarded.discard();
        final var observer = new BodyCollectingMessageObserver(TRUNCATE, 5) {
            @Override
            public void bodyRequested(AbstractBody body) {
            }

            @Override
            public void bodyComplete(AbstractBody body) {
            }
        };

        observer.bodyChunk(new Chunk("ab".getBytes(UTF_8)));
        observer.bodyChunk(new Chunk("cdefgh".getBytes(UTF_8)));
        observer.bodyChunk(new Chunk("ijk".getBytes(UTF_8)));

        assertTrue(observer.isTruncated());
        assertEquals("abcde", new String(observer.getBody(discarded).getContent(), UTF_8));
    }

    @Test
    void errorStrategyRejectionDuringReadMarksBodyFailedSoDiscardReadsNothingMore() {
        final var delegate = new ByteArrayInputStream("0123456789".getBytes(UTF_8));
        final var readCalls = new int[1];
        final var counting = new InputStream() {
            @Override
            public int read() {
                readCalls[0]++;
                return delegate.read();
            }

            @Override
            public int read(byte[] b, int off, int len) {
                readCalls[0]++;
                return delegate.read(b, off, len);
            }
        };
        final var body = new Body(counting, 10);
        body.addObserver(new BodyCollectingMessageObserver(ERROR, 5) {
            @Override
            public void bodyRequested(AbstractBody body) {
            }

            @Override
            public void bodyComplete(AbstractBody body) {
            }
        });

        assertThrows(RuntimeException.class, body::read);
        assertTrue(body.hasFailed());
        assertFalse(body.isRead());
        final int readsAtFailure = readCalls[0];

        assertDoesNotThrow(body::discard);
        assertEquals(readsAtFailure, readCalls[0]);
    }

    @Test
    void errorStrategyRejectionDuringDiscardMarksBodyFailedSoDiscardReadsNothingMore() {
        final var in = new ByteArrayInputStream("a\r\n0123456789\r\n0\r\n\r\n".getBytes(UTF_8));
        final var body = new ChunkedBody(in);
        body.addObserver(new CollectingObserver(ERROR, 5));

        assertThrows(RuntimeException.class, body::discard);
        assertTrue(body.hasFailed());
        assertFalse(body.isRead());
        final var unreadAtFailure = in.available();
        assertTrue(unreadAtFailure > 0);

        assertDoesNotThrow(body::discard);
        assertEquals(unreadAtFailure, in.available());
    }

    @ParameterizedTest
    @EnumSource
    void bodyOfExactlyTheLimitIsCollectedCompletely(BodyCollectingMessageObserver.Strategy strategy) {
        final var body = body();
        final var observer = new CollectingObserver(strategy, CONTENT.length());
        body.addObserver(observer);

        body.discard();

        assertEquals(CONTENT, observer.collected);
        assertFalse(observer.isTruncated());
    }

    @Test
    void errorStrategyRejectionDuringLazyChunkedReadMarksBodyFailed() throws IOException {
        final var in = new ByteArrayInputStream("a\r\n0123456789\r\n0\r\n\r\n".getBytes(UTF_8));
        final var body = new ChunkedBody(in);
        final var observer = new CollectingObserver(ERROR, 5);
        body.addObserver(observer);

        final var stream = body.getContentAsStream();
        assertThrows(RuntimeException.class, stream::read);
        assertTrue(body.hasFailed());
        assertFalse(body.isRead());
        assertTrue(observer.failed);
        assertThrows(ReadingBodyException.class, stream::read);
    }

    @Test
    void errorStrategyRejectionDuringBodyWriteStreamedMarksBodyFailed() {
        final var body = new Body(new ByteArrayInputStream("0123456789".getBytes(UTF_8)), 10);
        final var observer = new CollectingObserver(ERROR, 5);
        body.addObserver(observer);

        assertThrows(RuntimeException.class, () -> body.write(new PlainBodyTransferer(new ByteArrayOutputStream()), false));
        assertTrue(body.hasFailed());
        assertFalse(body.isRead());
        assertTrue(observer.failed);
    }

    @Test
    void errorStrategyRejectionDuringChunkedWriteStreamedMarksBodyFailed() {
        final var body = new ChunkedBody(new ByteArrayInputStream("a\r\n0123456789\r\n0\r\n\r\n".getBytes(UTF_8)));
        final var observer = new CollectingObserver(ERROR, 5);
        body.addObserver(observer);

        assertThrows(RuntimeException.class, () -> body.write(new PlainBodyTransferer(new ByteArrayOutputStream()), false));
        assertTrue(body.hasFailed());
        assertFalse(body.isRead());
        assertTrue(observer.failed);
    }

    @Test
    void writingBodyExceptionDuringWriteStreamedDoesNotMarkBodyFailed() {
        final var failingOut = new OutputStream() {
            @Override
            public void write(int b) throws IOException {
                throw new IOException("sink closed");
            }
        };

        final var plainBody = new Body(new ByteArrayInputStream("0123456789".getBytes(UTF_8)), 10);
        final var plainObserver = new CollectingObserver(ERROR, 5);
        plainBody.addObserver(plainObserver);
        assertThrows(WritingBodyException.class, () -> plainBody.write(new PlainBodyTransferer(failingOut), false));
        assertFalse(plainBody.hasFailed());
        assertFalse(plainObserver.failed);

        final var chunkedBody = new ChunkedBody(new ByteArrayInputStream("a\r\n0123456789\r\n0\r\n\r\n".getBytes(UTF_8)));
        final var chunkedObserver = new CollectingObserver(ERROR, 5);
        chunkedBody.addObserver(chunkedObserver);
        assertThrows(WritingBodyException.class, () -> chunkedBody.write(new PlainBodyTransferer(failingOut), false));
        assertFalse(chunkedBody.hasFailed());
        assertFalse(chunkedObserver.failed);
    }

    @Test
    void notifyBodyFailedPreservesOriginalExceptionWhenObserverThrowsError() {
        final var body = new Body(new ByteArrayInputStream("0123456789".getBytes(UTF_8)), 10);
        final var original = new IllegalStateException("chunk failed");
        final var secondary = new AssertionError("bodyFailed failed");
        final var thirdNotified = new boolean[1];
        body.addObserver(new MessageObserver() {
            @Override
            public void bodyRequested(AbstractBody b) {
            }

            @Override
            public void bodyChunk(byte[] buffer, int offset, int length) {
                throw original;
            }

            @Override
            public void bodyChunk(Chunk chunk) {
                throw original;
            }

            @Override
            public void bodyComplete(AbstractBody b) {
            }
        });
        body.addObserver(new MessageObserver() {
            @Override
            public void bodyRequested(AbstractBody b) {
            }

            @Override
            public void bodyChunk(byte[] buffer, int offset, int length) {
            }

            @Override
            public void bodyChunk(Chunk chunk) {
            }

            @Override
            public void bodyComplete(AbstractBody b) {
            }

            @Override
            public void bodyFailed(ReadingBodyException e) {
                throw secondary;
            }
        });
        body.addObserver(new MessageObserver() {
            @Override
            public void bodyRequested(AbstractBody b) {
            }

            @Override
            public void bodyChunk(byte[] buffer, int offset, int length) {
            }

            @Override
            public void bodyChunk(Chunk chunk) {
            }

            @Override
            public void bodyComplete(AbstractBody b) {
            }

            @Override
            public void bodyFailed(ReadingBodyException e) {
                thirdNotified[0] = true;
            }
        });

        final var thrown = assertThrows(IllegalStateException.class, () -> body.write(new PlainBodyTransferer(new ByteArrayOutputStream()), false));
        assertSame(original, thrown);
        assertTrue(thirdNotified[0]);
        assertTrue(body.hasFailed());
    }

    private static Body body() {
        return new Body(new ByteArrayInputStream(CONTENT.getBytes(UTF_8)), CONTENT.length());
    }

    private static CollectingObserver observe(AbstractBody body) {
        final var observer = new CollectingObserver();
        body.addObserver(observer);
        return observer;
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
