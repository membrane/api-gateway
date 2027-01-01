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

import com.predic8.membrane.core.util.ExceptionUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.channels.ClosedChannelException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

/**
 * A client that aborts while sending its body must produce exactly one exception, not a cascade of
 * follow-up errors from every component that touches the body afterwards.
 */
class BodyStickyErrorTest {

    private ThrowingInputStream stream;
    private Body body;

    @BeforeEach
    void setUp() {
        stream = ThrowingInputStream.closedChannel("partial");
        body = new Body(stream, 15_000_000); // a large upload, as in the reported case
    }

    @Test
    void firstReadThrowsWithOriginalCause() {
        ReadingBodyException e = assertThrows(ReadingBodyException.class, body::read);

        assertInstanceOf(ClosedChannelException.class, ExceptionUtil.getRootCause(e));
        assertTrue(ExceptionUtil.isPeerDisconnect(e));
        assertTrue(body.hasFailed());
        assertFalse(body.isRead());
    }

    @Test
    void secondReadThrowsSameExceptionWithoutTouchingTheStream() {
        ReadingBodyException first = assertThrows(ReadingBodyException.class, body::read);

        ReadingBodyException second = assertThrows(ReadingBodyException.class, body::read);
        ReadingBodyException third = assertThrows(ReadingBodyException.class, body::read);

        assertSame(first, second);
        assertSame(first, third);
        assertEquals(0, stream.getReadCallsAfterFailure());
    }

    @Test
    void allAccessorsRethrowTheRecordedException() {
        ReadingBodyException first = assertThrows(ReadingBodyException.class, body::read);

        assertSame(first, body.getObservedException()); // identifies which body a failure belongs to
        assertSame(first, assertThrows(ReadingBodyException.class, body::getContent));
        assertSame(first, assertThrows(ReadingBodyException.class, body::getContentAsStream));
        assertSame(first, assertThrows(ReadingBodyException.class, body::getLength));
        assertSame(first, assertThrows(ReadingBodyException.class, body::getRaw));
        assertSame(first, assertThrows(ReadingBodyException.class,
                () -> body.write(new PlainBodyTransferer(new ByteArrayOutputStream()), false)));

        assertEquals(0, stream.getReadCallsAfterFailure());
    }

    @Test
    void discardAfterFailureIsSilent() {
        assertThrows(ReadingBodyException.class, body::read);

        assertDoesNotThrow(body::discard);
        assertEquals(0, stream.getReadCallsAfterFailure());
    }

    @Test
    void toStringAfterFailureDoesNotRead() {
        assertThrows(ReadingBodyException.class, body::read);

        assertDoesNotThrow(body::toString);
        assertEquals(0, stream.getReadCallsAfterFailure());
    }

    @Test
    void messageDiscardBodySwallowsTheRecordedException() {
        Request request = new Request();
        request.setBody(body);
        assertThrows(ReadingBodyException.class, body::read);

        assertDoesNotThrow(request::discardBody);
        assertEquals(0, stream.getReadCallsAfterFailure());
    }

    /**
     * Whether a failed body leaves its connection out of step is decided by the handler that owns the connection,
     * not by the message's headers: those are forwarded, and the message may never have been on a connection.
     */
    @Test
    void messageDiscardBodyLeavesConnectionHeaderAlone() {
        final var request = new Request();
        request.setVersion("1.1");
        request.setBody(body);

        request.discardBody();

        assertTrue(request.getBody().hasFailed());
        assertTrue(request.isKeepAlive());
        assertNull(request.getHeader().getFirstValue(Header.CONNECTION));
    }

    /**
     * An Error leaves the stream at an unknown position as well.
     */
    @Test
    void errorWhileReadingFailsTheBody() {
        assertErrorFailsBody(AbstractBody::read);
    }

    @Test
    void errorWhileDiscardingFailsTheBody() {
        assertErrorFailsBody(AbstractBody::discard);
    }

    private static void assertErrorFailsBody(final Consumer<AbstractBody> access) {
        final var error = new Error("boom");
        final var stream = new ThrowingInputStream("partial".getBytes(), error);
        final var body = new Body(stream, 100);
        final var observer = new RecordingObserver();
        body.addObserver(observer);

        assertSame(error, assertThrows(Error.class, () -> access.accept(body)));

        assertTrue(body.hasFailed());
        assertFalse(body.isRead());
        assertSame(error, ExceptionUtil.getRootCause(body.getObservedException()));
        assertEquals(1, observer.errors.size());
        assertEquals(0, observer.completions);
        assertDoesNotThrow(body::discard);
        assertEquals(0, stream.getReadCallsAfterFailure());
    }

    /**
     * The body was consumed completely before the observers are told, so the connection is still in step.
     */
    @Test
    void errorOfAnObserverOnCompletionLeavesTheBodyRead() {
        final var error = new Error("boom");
        final var complete = new Body(new ByteArrayInputStream("complete".getBytes()), 8);
        complete.addObserver(new AbstractMessageObserver() {
            @Override
            public void bodyComplete(AbstractBody body) {
                throw error;
            }
        });

        assertSame(error, assertThrows(Error.class, complete::discard));

        assertTrue(complete.isRead());
        assertFalse(complete.hasFailed());
    }

    @Test
    void bodyFailedFiresOnceAndClearsObservers() {
        RecordingObserver observer = new RecordingObserver();
        body.addObserver(observer);

        assertThrows(ReadingBodyException.class, body::read);
        assertThrows(ReadingBodyException.class, body::read);

        assertEquals(1, observer.errors.size());
        assertEquals(0, observer.completions);
        assertTrue(body.getObservers().isEmpty());
    }

    @Test
    void observerSeesTheFailedStateWhileBeingNotified() {
        List<Boolean> latchWasArmed = new ArrayList<>();
        body.addObserver(new AbstractMessageObserver() {
            @Override
            public void bodyFailed(ReadingBodyException e) {
                latchWasArmed.add(body.hasFailed());
            }
        });

        assertThrows(ReadingBodyException.class, body::read);

        assertEquals(List.of(true), latchWasArmed);
    }

    @Test
    void throwingObserverDoesNotMaskTheOriginalException() {
        RuntimeException fromObserver = new RuntimeException("observer is broken");
        body.addObserver(new AbstractMessageObserver() {
            @Override
            public void bodyFailed(ReadingBodyException e) {
                throw fromObserver;
            }
        });

        ReadingBodyException e = assertThrows(ReadingBodyException.class, body::read);

        assertInstanceOf(ClosedChannelException.class, ExceptionUtil.getRootCause(e));
        assertArrayEquals(new Throwable[]{fromObserver}, e.getSuppressed());
    }

    @Test
    void lateObserverIsNotifiedImmediately() {
        assertThrows(ReadingBodyException.class, body::read);

        RecordingObserver observer = new RecordingObserver();
        body.addObserver(observer);

        assertEquals(1, observer.errors.size());
        assertTrue(body.getObservers().isEmpty());
    }

    @Test
    void failedBodyNeverBecomesRead() {
        RecordingObserver observer = new RecordingObserver();
        body.addObserver(observer);

        assertThrows(ReadingBodyException.class, body::read);

        // markAsRead() has no Failed -> Read transition, so bodyComplete can never follow bodyFailed
        assertFalse(body.isRead());
        assertTrue(body.hasFailed());
        assertEquals(0, observer.completions);

        assertThrows(ReadingBodyException.class, body::read);
        assertFalse(body.isRead());
        assertEquals(0, observer.completions);
    }

    @Test
    void streamedIsIndependentOfRead() {
        Body ok = new Body(new ByteArrayInputStream("hello".getBytes()), 5);

        ok.read();

        // "read" and "streamed" are orthogonal: consuming a body buffered does not mark it streamed
        assertTrue(ok.isRead());
        assertFalse(ok.wasStreamed());
        assertFalse(ok.hasFailed());
        assertNull(ok.getObservedException());
    }

    /**
     * The handlers use belongsTo() to attribute a failure to the client (request body) or the target
     * server (response body), which decides the log level.
     */
    @Test
    void belongsToIdentifiesTheFailingMessage() {
        Request request = new Request();
        request.setBody(body);
        Response healthy = Response.ok("fine").build();

        ReadingBodyException e = assertThrows(ReadingBodyException.class, body::read);

        assertTrue(e.belongsTo(request));
        assertFalse(e.belongsTo(healthy));
        assertFalse(e.belongsTo(null));
        assertFalse(new ReadingBodyException(new ClosedChannelException()).belongsTo(request),
                "an unrelated failure, despite being of the same type");
    }

    /**
     * ChunkedBody's lazy stream records the failure but throws the raw IOException, which a caller may
     * wrap again. That wrapper is a different object than the recorded exception, yet it reports the
     * same failure - otherwise the handlers would log "a message body" instead of naming the end that
     * actually died.
     */
    @Test
    void belongsToMatchesAWrapperAroundTheSameCause() {
        Request request = new Request();
        request.setBody(body);

        ReadingBodyException recorded = assertThrows(ReadingBodyException.class, body::read);
        // as MessageUtil / removeBodyFromBuffer do: wrap the IOException the stream threw
        ReadingBodyException rewrapped = new ReadingBodyException((Exception) recorded.getCause());

        assertNotSame(recorded, rewrapped);
        assertTrue(rewrapped.belongsTo(request));
    }

    private static class RecordingObserver extends AbstractMessageObserver {
        final List<ReadingBodyException> errors = new ArrayList<>();
        int completions;

        @Override
        public void bodyFailed(ReadingBodyException e) {
            errors.add(e);
        }

        @Override
        public void bodyComplete(AbstractBody body) {
            completions++;
        }
    }
}
