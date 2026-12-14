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

import com.predic8.membrane.core.transport.http2.frame.Frame;
import com.twitter.hpack.Encoder;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.lang.management.ManagementFactory;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

import static com.predic8.membrane.core.transport.http2.frame.Frame.TYPE_DATA;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.fail;

class PeerFlowControlTest {

    private final Settings settings = new Settings();
    private final ConcurrentHashMap<Integer, StreamInfo> streams = new ConcurrentHashMap<>();
    private final FrameSender sender = new FrameSender(new ByteArrayOutputStream(), new Encoder(4096), settings, streams, "test");
    private final StreamInfo stream = new StreamInfo(1, sender, settings, settings);

    @Test
    void senderStopFailsReserveWaitingForWindow() throws Exception {
        final var flowControl = exhaustedConnectionFlowControl();
        final var blocked = reserveAsync(flowControl, new AtomicReference<>());
        assertThrows(TimeoutException.class, () -> blocked.get(200, TimeUnit.MILLISECONDS));

        sender.stop();
        flowControl.senderStopped();

        final var e = assertThrows(ExecutionException.class, () -> blocked.get(2, TimeUnit.SECONDS));
        assertInstanceOf(IOException.class, e.getCause().getCause());
    }

    @Test
    void streamCloseFailsReserveWaitingForConnectionWindow() throws Exception {
        final var flowControl = sender.getConnectionFlowControl();
        flowControl.reserve(settings.getInitialWindowSize(), stream);
        final var thread = new AtomicReference<Thread>();
        final var blocked = reserveAsync(flowControl, thread);
        // Reset only once the writer waits: before that, it would fail on the closed stream without waiting.
        awaitWaitingOn(flowControl, thread);

        stream.sendHeaders();
        stream.sendRstStream();

        final var e = assertThrows(ExecutionException.class, () -> blocked.get(2, TimeUnit.SECONDS));
        assertInstanceOf(IOException.class, e.getCause().getCause());
    }

    /**
     * Closing the stream drops its buffered DATA, which gives connection window back and wakes the waiting writer.
     * That window must not be reserved for the closed stream.
     */
    @Test
    void streamCloseFailsReserveWokenByDroppedData() throws Exception {
        streams.put(1, stream);
        stream.sendHeaders();
        final var flowControl = sender.getConnectionFlowControl();
        flowControl.reserve(settings.getInitialWindowSize(), stream);
        final var data = new Frame();
        data.fill(TYPE_DATA, 0, 1, new byte[1], 0, 1);
        sender.sendData(data);
        final var thread = new AtomicReference<Thread>();
        final var blocked = reserveAsync(flowControl, thread);
        // Reset only once the writer waits: before that, it would take the window given back and not wait at all.
        awaitWaitingOn(flowControl, thread);

        stream.sendRstStream();

        final var e = assertThrows(ExecutionException.class, () -> blocked.get(2, TimeUnit.SECONDS));
        assertInstanceOf(IOException.class, e.getCause().getCause());
    }

    @Test
    void interruptFailsReserveWaitingForWindow() throws Exception {
        final var flowControl = exhaustedConnectionFlowControl();
        final var thread = new AtomicReference<Thread>();
        final var blocked = reserveAsync(flowControl, thread);
        assertThrows(TimeoutException.class, () -> blocked.get(200, TimeUnit.MILLISECONDS));

        thread.get().interrupt();

        final var e = assertThrows(ExecutionException.class, () -> blocked.get(2, TimeUnit.SECONDS));
        assertInstanceOf(InterruptedIOException.class, e.getCause().getCause());
    }

    @Test
    void reserveGetsOnlyTheAvailableWindow() throws Exception {
        final var flowControl = new PeerFlowControl(0, sender, settings);
        flowControl.reserve(settings.getInitialWindowSize() - 3, stream);

        assertEquals(3, flowControl.reserve(10, stream));
    }

    @Test
    void reserveGetsAtMostTheWantedLength() throws Exception {
        assertEquals(10, new PeerFlowControl(0, sender, settings).reserve(10, stream));
    }

    @Test
    void unreserveWakesReserveWaitingForWindow() throws Exception {
        final var flowControl = exhaustedConnectionFlowControl();
        final var blocked = reserveAsync(flowControl, new AtomicReference<>());
        assertThrows(TimeoutException.class, () -> blocked.get(200, TimeUnit.MILLISECONDS));

        flowControl.unreserve(1);

        assertEquals(1, blocked.get(2, TimeUnit.SECONDS));
    }

    private PeerFlowControl exhaustedConnectionFlowControl() throws IOException {
        final var flowControl = new PeerFlowControl(0, sender, settings);
        flowControl.reserve(settings.getInitialWindowSize(), stream);
        return flowControl;
    }

    private static void awaitWaitingOn(Object monitor, AtomicReference<Thread> thread) throws InterruptedException {
        final var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (System.nanoTime() < deadline) {
            final var t = thread.get();
            final var info = t == null ? null : ManagementFactory.getThreadMXBean().getThreadInfo(t.threadId());
            if (info != null && info.getThreadState() == Thread.State.WAITING && info.getLockInfo() != null
                    && info.getLockInfo().getIdentityHashCode() == System.identityHashCode(monitor))
                return;
            Thread.sleep(10);
        }
        fail("The reservation did not start waiting for window.");
    }

    private CompletableFuture<Integer> reserveAsync(PeerFlowControl flowControl, AtomicReference<Thread> thread) {
        return CompletableFuture.supplyAsync(() -> {
            thread.set(Thread.currentThread());
            try {
                return flowControl.reserve(1, stream);
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        });
    }
}
