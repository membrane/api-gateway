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

import com.predic8.membrane.core.http.*;
import com.predic8.membrane.core.transport.http2.frame.DataFrame;
import com.predic8.membrane.core.transport.http2.frame.FatalConnectionException;
import com.predic8.membrane.core.transport.http2.frame.Frame;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.annotation.concurrent.GuardedBy;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.concurrent.LinkedTransferQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

import static com.predic8.membrane.core.transport.http2.frame.Error.ERROR_PROTOCOL_ERROR;
import static com.predic8.membrane.core.transport.http2.frame.Frame.TYPE_DATA;
import static com.predic8.membrane.core.transport.http2.frame.HeadersFrame.FLAG_END_STREAM;

public class StreamInfo {
    private static final Logger log = LoggerFactory.getLogger(StreamInfo.class);

    /** Queued behind the received DATA frames to tell the body reader that no more will arrive. */
    private static final DataFrame ABORTED = createAbortedMarker();

    private final FrameSender sender;

    private final FlowControl flowControl;
    private final PeerFlowControl peerFlowControl;
    private final LinkedTransferQueue<DataFrame> dataFramesReceived = new LinkedTransferQueue<>();
    private final int streamId;
    private final LinkedTransferQueue<Frame> dataFramesToBeSent = new LinkedTransferQueue<>();
    private final Semaphore bufferedDataFrames = new Semaphore(4);
    private StreamState state = StreamState.IDLE;
    /** Mirrors reaching CLOSED, for writers waiting for window: they hold its monitor, so they must not lock this. */
    private volatile boolean closed;
    /** Set by the receiver thread, detached by the frame sender thread when it closes the stream. */
    private volatile Message message;
    private boolean isTrailer;
    private volatile IOException abortCause;
    private volatile boolean refused;
    /** Whether the peer ended its message before receiving was aborted, see {@link #isMessageComplete()}. */
    private volatile boolean messageComplete;
    /** The content-length the message declares, or -1. Accessed on the receiver thread only. */
    private long expectedContentLength = -1;
    private long receivedContentLength;
    /**
     * Whether we reset the stream because of a stream error the peer caused. Set by the receiver thread, read by the
     * frame sender in {@link #closeForResetAfterEndStream()}.
     */
    private volatile boolean resetForStreamError;
    /** Why the message received on the stream is malformed, null if it is not. */
    private volatile String malformedReason;
    /** Whether the peer's side is reset once ours has ended, see {@link #resetPeerAfterEndStream()}. */
    private volatile boolean resetPeerAfterEndStream;
    @GuardedBy("this")
    private boolean closedByOurReset;
    /** Whether the stream carries a HEAD request we sent, whose response has no content. */
    private volatile boolean headRequest;

    public StreamInfo(int streamId, FrameSender sender, Settings peerSettings, Settings ourSettings) {
        this.streamId = streamId;
        this.sender = sender;
        if (streamId == 0) {
            peerFlowControl = null;
            flowControl = null;
        } else {
            peerFlowControl = new PeerFlowControl(streamId, sender, peerSettings);
            flowControl = new FlowControl(streamId, sender, ourSettings);
        }

    }

    public void receivedDataFrame(DataFrame df) throws IOException {
        if (df.getDataLength() == 0 && !df.isEndStream()) {
            // Gives the body reader nothing to read. Queued, empty frames would fill the memory (CVE-2019-9518). Their
            // padding counts against the window, so it is given back at once.
            flowControl.received(df.getFrame().getLength());
            flowControl.processed(df.getFrame().getLength());
            return;
        }
        // Before the body reader gets the last frame: a fast response would otherwise find the peer's side still open
        // and reset it.
        if (df.isEndStream())
            receivedEndStream(true);
        // Nothing reads past the abort marker, so DATA received after an abort is not queued.
        if (abortCause == null)
            dataFramesReceived.add(df);
        flowControl.received(df.getFrame().getLength());
    }

    void expectContentLength(long contentLength) {
        expectedContentLength = contentLength;
    }

    void setHeadRequest(boolean headRequest) {
        this.headRequest = headRequest;
    }

    boolean isHeadRequest() {
        return headRequest;
    }

    /**
     * Counts received DATA against the declared content-length.
     *
     * @return false if more DATA arrived than declared, or the stream ends with less. Only once: the stream gets
     *         reset then, so DATA still in flight is not checked anymore.
     */
    boolean keepsContentLength(int dataLength, boolean endStream) {
        if (expectedContentLength < 0)
            return true;
        receivedContentLength += dataLength;
        if (receivedContentLength <= expectedContentLength && (!endStream || receivedContentLength == expectedContentLength))
            return true;
        expectedContentLength = -1;
        return false;
    }

    /**
     * Checks DATA, received next, against the receive window granted to the peer (RFC 9113 §6.9.1).
     *
     * @param initialWindowSize the largest initial window size the peer may apply, see
     *                          {@link FlowControl#exceedsWindow(int, int)}
     * @return true if the DATA exceeds the window
     */
    boolean exceedsReceiveWindow(int length, int initialWindowSize) {
        return flowControl.exceedsWindow(length, initialWindowSize);
    }

    /** Marks the stream as reset because of a stream error the peer caused, see {@link #isResetForStreamError()}. */
    synchronized void resetForStreamError() {
        resetForStreamError = true;
    }

    /**
     * As {@link #resetForStreamError()}, for a malformed message. A call still sending its request can be woken up by
     * the reset before the message handler is told, so the reason is available before the reset is written.
     */
    void resetForMalformedMessage(String reason) {
        malformedReason = reason;
        resetForStreamError();
    }

    String getMalformedReason() {
        return malformedReason;
    }

    /**
     * Whether we reset the stream because of a stream error the peer caused, such as DATA beyond the window. More frames
     * may still be in flight then, until the reset is written and the stream closed: they are dropped, so that the
     * stream is reset only once.
     */
    boolean isResetForStreamError() {
        return resetForStreamError;
    }

    /** The number of received DATA frames waiting for the body reader, including the marker of an abort. */
    int getReceivedDataFramesQueued() {
        return dataFramesReceived.size();
    }

    public DataFrame removeDataFrame() throws IOException {
        try {
            DataFrame dataFrame = dataFramesReceived.poll(1, TimeUnit.MINUTES);
            if (dataFrame == ABORTED)
                throw abortCause;
            if (dataFrame != null) {
                flowControl.processed(dataFrame.getFrame().getLength());
            }
            return dataFrame;
        } catch (InterruptedException e) {
            // Returning null would make the body reader poll again, which fails immediately: it would spin.
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Interrupted while waiting for DATA on HTTP/2 stream " + streamId);
        }
    }

    /**
     * Makes the body reader fail once it has consumed the DATA frames received so far, as no more will
     * arrive, e.g. because the stream was reset or the connection was closed. Called on the receiver thread, or on the
     * frame sender thread by {@link #closeForResetAfterEndStream()}.
     */
    synchronized void abortReceiving(IOException cause) {
        if (abortCause != null)
            return;
        abortCause = cause;
        dataFramesReceived.add(ABORTED);
    }

    /**
     * Marks the stream as refused, before its RST_STREAM(REFUSED_STREAM) is queued. Until it is written, the stream
     * stays known to the frame sender, but must not count against the concurrent stream limit anymore.
     */
    void refuse(IOException cause) {
        refused = true;
        abortReceiving(cause);
    }

    boolean isRefused() {
        return refused;
    }

    private static DataFrame createAbortedMarker() {
        final var frame = new Frame();
        frame.fill(TYPE_DATA, 0, 0, null, 0, 0);
        return frame.asData();
    }

    public AbstractBody createBody() {
        return new Http2Body();
    }

    /** Wakes this stream's writers waiting to send DATA, after the frame sender stopped. */
    void senderStopped() {
        bufferedDataFrames.release();
        if (peerFlowControl != null)
            peerFlowControl.senderStopped();
    }

    public PeerFlowControl getPeerFlowControl() {
        return peerFlowControl;
    }

    public int getStreamId() {
        return streamId;
    }

    boolean isClosed() {
        return closed;
    }

    public synchronized void receivedRstStream(int errorCode) {
        if (state == StreamState.IDLE)
            return;
        abortReceiving(new IOException("HTTP/2 stream %d was reset by the peer with error code %d.".formatted(streamId, errorCode)));
        setState(StreamState.CLOSED);
        // TODO: stop sending frames
    }

    /** Whether the peer sent its message completely. Stays true if the connection ends afterwards. */
    boolean isMessageComplete() {
        return messageComplete;
    }

    public synchronized void receivedEndStream(boolean fromDataFrame) {
        if (abortCause == null)
            messageComplete = true;
        if (state == StreamState.OPEN)
            setState(StreamState.HALF_CLOSED_REMOTE);
        if (state == StreamState.HALF_CLOSED_LOCAL)
            setState(StreamState.CLOSED);

        if (!fromDataFrame) {
            // fake 0-length data frame so that the body is terminated
            Frame frame = new Frame();
            frame.fill(TYPE_DATA,
                    FLAG_END_STREAM,
                    streamId,
                    null,
                    0,
                    0);
            dataFramesReceived.add(frame.asData());
        }
    }

    /**
     * @return false if the block is to be ignored: we closed the stream with RST_STREAM, e.g. after our END_STREAM or
     *         to cancel a call, possibly after the receiver looked it up, and frames still in flight are ignored then
     *         (RFC 9113 §5.1).
     */
    public synchronized boolean receivedHeaders() throws IOException {
        if (state == StreamState.CLOSED && closedByOurReset)
            return false;
        if (state != StreamState.IDLE && state != StreamState.RESERVED_REMOTE && state != StreamState.RESERVED_LOCAL && state != StreamState.OPEN && state != StreamState.HALF_CLOSED_LOCAL)
            throw new FatalConnectionException(ERROR_PROTOCOL_ERROR);

        if (state == StreamState.IDLE)
            setState(StreamState.OPEN);

        if (state == StreamState.RESERVED_REMOTE)
            setState(StreamState.HALF_CLOSED_LOCAL);

        isTrailer = true;
        return true;
    }

    /** The next HEADERS frame carries the final response rather than a trailer. */
    void receivedInterimResponse() {
        isTrailer = false;
        message = null;
    }

    /**
     * Sets the trailer of the message and ends it, unless the stream was closed meanwhile, e.g. by our reset: the
     * message is detached then and must not change anymore. Both in one step: a reset by the frame sender in between
     * would make the body reader fail, although the message is complete.
     */
    synchronized void receivedTrailer(Message message, Header trailer) {
        if (state != StreamState.CLOSED)
            message.getBody().setTrailer(trailer);
        receivedEndStream(false);
    }

    private void setState(StreamState state) {
        this.state = state;

        // detach message, since no trailers can follow, once the CLOSED state has been reached
        if (state == StreamState.CLOSED) {
            message = null;
            // Before the buffered DATA is dropped: that gives window back and wakes writers, which must see the close.
            closed = true;
            // Within the synchronized transition, so whoever sees CLOSED also sees the stream removed.
            sender.streamClosed(this);
            // The peer grants no more window for a closed stream: writers waiting for it would wait forever.
            if (peerFlowControl != null)
                peerFlowControl.streamClosed();
            sender.getConnectionFlowControl().streamClosed();
        }

        log.debug("streamId=" + streamId + " changed state to " + state);
    }

    public void receivedPriority() {
        // nothing to do
    }

    public synchronized void sendRstStream() {
        if (state == StreamState.IDLE)
            return;

        if (state != StreamState.CLOSED)
            closedByOurReset = true;
        setState(StreamState.CLOSED);
    }

    public synchronized void sendHeaders() {
        if (state == StreamState.IDLE)
            setState(StreamState.OPEN);
        if (state == StreamState.RESERVED_LOCAL)
            setState(StreamState.HALF_CLOSED_REMOTE);
    }

    /** Whether we closed the stream with RST_STREAM, see {@link FrameSender#wasResetByUs(int)}. */
    synchronized boolean isClosedByOurReset() {
        return closedByOurReset;
    }

    /**
     * Has the frame sender end the peer's side with RST_STREAM(NO_ERROR) once it has written our END_STREAM, if the
     * peer is still sending then. Used for a response that is complete before the request: the rest of the request
     * is not read, so the stream would stay open, keep its DATA and count against the concurrent stream limit
     * (RFC 9113 §8.1).
     */
    void resetPeerAfterEndStream() {
        resetPeerAfterEndStream = true;
    }

    /**
     * Called by the frame sender after it wrote our END_STREAM. Closes the stream if {@link #resetPeerAfterEndStream()}
     * was asked for and the peer has not ended its side. Not if a stream error was found meanwhile: its RST_STREAM is
     * queued already, and it would be dropped for the closed stream (RFC 9113 §8.1.1). A body reader fails once it has
     * consumed the DATA received so far: the closed stream is forgotten, so nothing else would wake it.
     *
     * @return whether the stream was closed, so the frame sender has to write RST_STREAM(NO_ERROR)
     */
    synchronized boolean closeForResetAfterEndStream() {
        if (!resetPeerAfterEndStream || resetForStreamError || state != StreamState.HALF_CLOSED_LOCAL)
            return false;
        closedByOurReset = true;
        abortReceiving(new IOException("HTTP/2 stream %d was reset after the response, before the request ended.".formatted(streamId)));
        setState(StreamState.CLOSED);
        return true;
    }

    public synchronized void sendEndStream() {
        if (state == StreamState.OPEN)
            setState(StreamState.HALF_CLOSED_LOCAL);
        if (state == StreamState.HALF_CLOSED_REMOTE)
            setState(StreamState.CLOSED);
    }

    private class Http2Body extends AbstractBody {

        /** Captured when the body is created: a violation resets the expectation, the body fails then. */
        private final long declaredLength = expectedContentLength;
        long streamedLength = 0;
        Header trailer;

        /**
         * @return the request's content-length. DATA beyond it resets the stream (RFC 9113 §8.1.1), so the
         *         body never yields more.
         */
        @Override
        public long getDeclaredLength() {
            return declaredLength;
        }

        /**
         * Reads no further than the frame that takes the body beyond {@code maxLength}.
         */
        @Override
        protected boolean readChunksWithin(long maxLength) throws IOException {
            long length = 0;
            while(true) {
                DataFrame df = removeDataFrame();
                if (df == null)
                    continue;
                final var chunk = new Chunk(createByteArray(df));
                chunks.add(chunk);
                if (chunk.getLength() > 0)
                    for (MessageObserver observer : observers)
                        observer.bodyChunk(chunk);

                length += chunk.getLength();
                if (length > maxLength)
                    return false;
                if (df.isEndStream())
                    return true;
            }
        }

        private byte[] createByteArray(DataFrame df) {
            // TODO this has bad performance, can be avoided by subclassing Chunk
            int len = df.getDataLength();
            byte[] buf = new byte[len];
            if (len > 0)
                System.arraycopy(df.getContent(), df.getDataStartIndex(), buf, 0, len);
            return buf;
        }

        @Override
        protected void writeAlreadyRead(AbstractBodyTransferer out) throws IOException {
            if (getLength() > 0) { // reads the body if it is not read yet
                requireContentRetained();
                // chunk by chunk: copying them into one array would hold the body twice, and fails above 2 GiB
                for (Chunk chunk : chunks)
                    if (chunk.getLength() > 0)
                        out.write(chunk);
            }
            out.finish(trailer);
        }

        /**
         * @return <code>true</code>: a discarded body is not retained, as it can be of any size
         */
        @Override
        protected boolean dropsContentOnDiscard() {
            return true;
        }

        /**
         * Reads the rest of the body, so that the stream completes, passing it to the observers without keeping it.
         */
        @Override
        protected DropOutcome dropContent() throws IOException {
            chunks.clear();
            while (true) {
                final var df = removeDataFrame();
                if (df == null)
                    continue;
                final var len = df.getDataLength();
                if (len > 0)
                    for (MessageObserver observer : observers)
                        observer.bodyChunk(df.getContent(), df.getDataStartIndex(), len);
                if (df.isEndStream())
                    return DropOutcome.DRAINED;
            }
        }

        @Override
        protected void writeStreamed(AbstractBodyTransferer out) {
            chunks.clear();
            while (true) {
                DataFrame df;
                try {
                    df = removeDataFrame();
                } catch (IOException e) {
                    throw fail(e);
                }
                if (df == null)
                    continue;
                int len = df.getDataLength();
                if (len > 0) {
                    try {
                        out.write(df.getContent(), df.getDataStartIndex(), len);
                    } catch (IOException e) {
                        throw new WritingBodyException(e);
                    }
                    try {
                        for (MessageObserver observer : observers)
                            observer.bodyChunk(df.getContent(), df.getDataStartIndex(), len);
                    } catch (Error | RuntimeException e) {
                        failUnlessRead(e);
                        throw e;
                    }
                    streamedLength += len;
                }

                if (df.isEndStream())
                    break;
            }
            try {
                out.finish(trailer);
            } catch (IOException e) {
                throw new WritingBodyException(e);
            }
            markAsRead();
        }

        @Override
        protected byte[] getRawLocal() {
            if (chunks.isEmpty()) {
                log.debug("Chunks list is empty (hash={})", hashCode());
                return new byte[0];
            }

            return getContent();
        }

        @Override
        public long getLength() {
            if (wasStreamed())
                return streamedLength;
            return super.getLength();
        }

        @Override
        public boolean hasTrailer() {
            return trailer != null;
        }

        @Override
        public Header getTrailer() {
            return trailer;
        }

        @Override
        public boolean setTrailer(Header trailer) {
            this.trailer = trailer;
            return true;
        }
    }

    /**
     * Do not use within the logic part.
     */
    public synchronized StreamState getState() {
        return state;
    }

    public LinkedTransferQueue<Frame> getDataFramesToBeSent() {
        return dataFramesToBeSent;
    }

    public Semaphore getBufferedDataFrames() {
        return bufferedDataFrames;
    }

    public Message getMessage() {
        return message;
    }

    public void setMessage(Message message) {
        this.message = message;
    }

    public boolean isTrailer() {
        return isTrailer;
    }

    @Override
    public String toString() {
        return "StreamInfo{" +
                "streamId=" + streamId +
                ", state=" + state +
                '}';
    }
}
