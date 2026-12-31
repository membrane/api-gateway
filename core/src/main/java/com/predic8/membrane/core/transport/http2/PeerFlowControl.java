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

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.annotation.concurrent.GuardedBy;
import java.io.IOException;
import java.io.InterruptedIOException;

public class PeerFlowControl {
    private static final Logger log = LoggerFactory.getLogger(PeerFlowControl.class);

    private final int streamId;
    private final FrameSender sender;

    @GuardedBy("this")
    public long peerWindowSize;
    @GuardedBy("this")
    public long peerWindowPosition;

    public PeerFlowControl(int streamId, FrameSender sender, Settings peerSettings) {
        this.streamId = streamId;
        this.sender = sender;
        peerWindowSize = peerSettings.getInitialWindowSize();
    }

    public synchronized void increment(int delta) {
        peerWindowSize += delta;
        if (log.isDebugEnabled())
            log.debug("stream=" + streamId + " size=" + peerWindowSize + " pos=" + peerWindowPosition + " diff=" + (peerWindowSize - peerWindowPosition));
        notifyAll();
    }

    /**
     * Increments the window as the peer asked, by a WINDOW_UPDATE or a change of SETTINGS_INITIAL_WINDOW_SIZE.
     *
     * @return false if the window would exceed 2^31-1, a flow-control error (RFC 9113 §6.9.1, §6.9.2). The window is
     *         left unchanged then.
     */
    public synchronized boolean tryIncrement(int delta) {
        if (available() + delta > Integer.MAX_VALUE)
            return false;
        increment(delta);
        return true;
    }

    private void used(int length) {
        peerWindowPosition += length;
        if (log.isDebugEnabled())
            log.debug("stream=" + streamId + " size=" + peerWindowSize + " pos=" + peerWindowPosition + " diff=" + (peerWindowSize - peerWindowPosition));
    }

    private long available() {
        return peerWindowSize - peerWindowPosition;
    }

    /**
     * Reserves up to {@code wantLength} bytes of the window, waiting only while none is available. The peer grants
     * more window only for DATA it received, so waiting until all of {@code wantLength} fits could wait forever.
     *
     * @param streamInfo the stream that wants to send, which may differ from this window's stream for the connection window
     * @return the number of bytes reserved, between 1 and {@code wantLength}
     * @throws StreamClosedException if the stream is closed while waiting, as the peer will not grant more window then
     * @throws FrameSenderStoppedException if the frame sender stops while waiting, for the same reason
     */
    public synchronized int reserve(int wantLength, StreamInfo streamInfo) throws IOException {
        final var streamId = streamInfo.getStreamId();
        boolean warned = false;
        while (available() <= 0) {
            if (sender.isStopped())
                throw new FrameSenderStoppedException("HTTP/2 frame sender stopped while stream %d waited for flow-control window".formatted(streamId));
            if (streamInfo.isClosed())
                throw new StreamClosedException("HTTP/2 stream %d was closed while it waited for flow-control window".formatted(streamId));
            if (!warned) {
                log.warn("stream " + streamId + " blocked because of flow control on stream " + this.streamId + ".");
                warned = true;
            }
            try {
                wait();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new InterruptedIOException("Interrupted while stream %d waited for flow-control window".formatted(streamId));
            }
        }
        // Woken by window that the closed stream's dropped DATA gave back. A writer that did not wait goes on, as a
        // response may have arrived before the reset (RFC 9113 §8.1).
        if (warned && streamInfo.isClosed())
            throw new StreamClosedException("HTTP/2 stream %d was closed while it waited for flow-control window".formatted(streamId));

        final var length = (int) Math.min(wantLength, available());
        used(length);
        return length;
    }

    /** Returns window reserved by {@link #reserve(int, StreamInfo)} that will not be used. */
    public synchronized void unreserve(int length) {
        used(-length);
        notifyAll();
    }

    /** Wakes writers waiting in {@link #reserve(int, StreamInfo)}, so they notice that the frame sender stopped. */
    synchronized void senderStopped() {
        notifyAll();
    }

    /** Wakes writers waiting in {@link #reserve(int, StreamInfo)}, so they notice that their stream was closed. */
    synchronized void streamClosed() {
        notifyAll();
    }

}
