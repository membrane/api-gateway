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

package com.predic8.membrane.core.http;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

import static com.predic8.membrane.core.http.BodyLengthCheck.TOO_LONG;
import static com.predic8.membrane.core.http.BodyLengthCheck.WITHIN;
import static com.predic8.membrane.core.http.BodyState.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * An HTTP message body (request or response), as it is received or constructed
 * internally by Membrane.
 * <p>
 * (Sending a body is handled by one of the {@link AbstractBodyTransferer}s.)
 * <p>
 * To read a body, use the concrete implementation {@link ChunkedBody} (iff
 * "Transfer-Encoding: chunked" is used) or {@link Body} (iff not). To construct
 * a body within Membrane, {@link Body} is used by some helper method like
 * {@link Response.ResponseBuilder#body(String)}.
 * <p>
 * This class supports "streaming" the body: If a HTTP message is directly
 * forwarded by Membrane (without any component reading or changing the
 * message's body), the incoming network stream's buffer is directly written to
 * the output stream. This allows Membrane to perform very well in this
 * situation.
 * <p>
 * Repeatedly accessing the body (using streams or not) is supported. Body
 * Streams do not have to be read completely. Accessing the body from multiple
 * threads is illegal. Using a Body Stream after the Body as been accessed by
 * someone else (using streams or not) is illegal.
 * <p>
 * A body's content is not changed in place. To change a message's body, set a new one with
 * {@link Message#setBody(AbstractBody)}.
 * <p>
 * Failing to read a body is terminal: the {@link ReadingBodyException} is recorded (see
 * {@link #fail(IOException)}), the observers are notified via
 * {@link MessageObserver#bodyFailed(ReadingBodyException)} and every later access re-throws that same
 * exception instead of touching the (dead) stream again. This keeps the original cause visible rather
 * than replacing it with a follow-up error like "stream is closed".
 * <p>
 * Public instance methods must not throw {@link IOException}s. Throw an
 * unchecked {@link ReadingBodyException} or {@link WritingBodyException} instead.
 * (This is enforced by the BodyDoesntThrowIOExceptionTest .)
 */
public abstract class AbstractBody {
	private static final Logger log = LoggerFactory.getLogger(AbstractBody.class.getName());

	/**
	 * Largest body we will materialize into a single {@code byte[]}. A JVM cannot
	 * allocate an array larger than {@link Integer#MAX_VALUE} elements (some VMs stop
	 * a few bytes short), so anything above this can only be streamed, not buffered.
	 */
	static final int MAX_ARRAY_LENGTH = Integer.MAX_VALUE - 8;

	/**
	 * How far consuming this body has got. Never assign directly: go through {@link #markAsRead()} or
	 * {@link #fail(IOException)}, which enforce the transitions.
	 */
	private BodyState state = UNREAD;

	protected final List<Chunk> chunks = new ArrayList<>();
	protected final List<MessageObserver> observers = new ArrayList<>(1);

	/**
	 * What happens to the content once it is consumed. Orthogonal to {@link #state}: a streamed or
	 * discarded body still becomes {@link BodyState.Read} once it has been consumed completely.
	 */
	private Retention retention = Retention.RETAINED;

	private enum Retention {
		/** Read into {@link #chunks}, where it stays. */
		RETAINED,
		/** Passed through to the receiver without being retained. */
		STREAMED,
		/** Dropped without being retained, e.g. because nobody needed it. */
		DISCARDED
	}

	public void read() {
		if (isRead())
			return;

		readFromStart(Long.MAX_VALUE);
	}

	/**
	 * Reads the body into memory like {@link #read()}, unless it is longer than {@code maxLength} bytes.
	 * <p>
	 * Reading stops as soon as more than {@code maxLength} bytes have arrived, so a longer body is not
	 * held in memory beyond that point. Such a body is abandoned: it fails with a
	 * {@link BodyLengthExceededException} and the rest of it is left in the stream, so its connection is
	 * closed instead of reused. A body whose {@linkplain #getDeclaredLength() declared length} is longer
	 * is abandoned without being requested from the observers, so a client waiting for "100 Continue" is
	 * not asked to send it. A body that is already in memory is only measured.
	 *
	 * @param maxLength the largest length in bytes the body may have
	 * @throws ReadingBodyException if reading from the stream fails, or failed earlier
	 * @throws IllegalStateException if the body was discarded: it holds nothing, whatever its length was
	 */
	public BodyLengthCheck readUpTo(long maxLength) {
		throwIfFailed();
		if (retention == Retention.DISCARDED)
			throw new IllegalStateException("Cannot measure body after it was discarded.");
		if (isRead())
			return getLength() <= maxLength ? WITHIN : TOO_LONG;

		requireReadable();

		if (getDeclaredLength() > maxLength)
			return abandon(maxLength);

		return readFromStart(maxLength);
	}

	private BodyLengthCheck readFromStart(long maxLength) {
		requireReadable();

		for (MessageObserver observer : observers)
			observer.bodyRequested(this);

		chunks.clear();
		return readRest(maxLength);
	}

	/**
	 * Reads what is left of the body after the observers were told it is requested, keeping what
	 * {@link #chunks} already hold. Abandons the body if it is longer than {@code maxLength} bytes.
	 */
	protected final BodyLengthCheck readRest(long maxLength) {
		try {
			if (!readChunksWithin(maxLength))
				return abandon(maxLength);
		} catch (IOException e) {
			throw fail(e);
		} catch (Error | RuntimeException e) {
			failUnlessRead(e);
			throw e;
		}
		markAsRead();
		return WITHIN;
	}

	private BodyLengthCheck abandon(long maxLength) {
		fail(new BodyLengthExceededException(maxLength));
		return TOO_LONG;
	}

	/**
	 * @return the length the body announced before it is read, or {@code -1} if it is not known up front.
	 *         Unlike {@link #getLength()}, this never reads the body. A body with a declared length never
	 *         yields more than that.
	 */
	public long getDeclaredLength() {
		return -1;
	}

	/**
	 * Reads the rest of the body into {@link #chunks}, passing the new chunks to the observers. Stops once
	 * {@link #chunks} hold more than {@code maxLength} bytes; {@link #read()} passes
	 * {@link Long#MAX_VALUE}.
	 *
	 * @return <code>false</code> if the body is longer than {@code maxLength} bytes
	 */
	protected abstract boolean readChunksWithin(long maxLength) throws IOException;

	/**
	 * @return the number of bytes in {@link #chunks}, without reading anything
	 */
	protected long getLengthOfChunks() {
		long length = 0;
		for (Chunk chunk : chunks)
			length += chunk.getLength();
		return length;
	}

	/**
	 * Consumes the rest of the body, so that the connection can carry the next message. Does nothing if
	 * the body was already read, streamed, or has failed.
	 * <p>
	 * A body that {@linkplain #dropsContentOnDiscard() drops its content} passes it to the observers
	 * without retaining it; any other body is read into memory. A body that is
	 * {@linkplain DropOutcome.Abandoned abandoned} instead of drained is marked failed without an
	 * exception, so that its connection is closed instead of reused.
	 *
	 * @throws ReadingBodyException if reading from the stream fails or the body ends early
	 */
	public final void discard() {
		switch (state) {
			case Failed(var cause) -> {
				// Nothing left to drain and no reason to bother the caller: discard() is a best-effort
				// operation (see Message.discardBody()).
				log.debug("Not discarding body: reading it already failed ({}).", cause.getMessage());
				return;
			}
			case Read ignored -> {
				return;
			}
			case Unread ignored -> {
				// consume it below
			}
		}
		if (wasStreamed())
			return;

		if (!dropsContentOnDiscard()) {
			read();
			return;
		}

		retention = Retention.DISCARDED; // before observers learn the body is complete and look for its content
		for (MessageObserver observer : observers)
			observer.bodyRequested(this);
		try {
			switch (dropContent()) {
				case DropOutcome.Drained ignored -> markAsRead();
				case DropOutcome.Abandoned(var reason) -> fail(new IOException(reason));
			}
		} catch (IOException e) {
			throw fail(e);
		} catch (Error | RuntimeException e) {
			failUnlessRead(e);
			throw e;
		}
	}

	/**
	 * How {@link #dropContent()} left the body. A failure to drain it is not an outcome but an
	 * {@link IOException}.
	 */
	protected sealed interface DropOutcome {

		/** Consumed completely: the stream is positioned after the body. */
		record Drained() implements DropOutcome {}

		/**
		 * Deliberately not consumed, the stream is left untouched. The body cannot become read, as that
		 * would let the connection be reused with the body still in it.
		 *
		 * @param reason why the body was not drained, recorded as the cause of the failure
		 */
		record Abandoned(String reason) implements DropOutcome {}

		DropOutcome DRAINED = new Drained();
	}

	/**
	 * @return whether {@link #discard()} drops the content via {@link #dropContent()} instead of reading
	 *         it into memory
	 */
	protected boolean dropsContentOnDiscard() {
		return false;
	}

	/**
	 * Consumes the rest of the content without retaining it, passing it to the observers. Called by
	 * {@link #discard()} for bodies that {@linkplain #dropsContentOnDiscard() drop their content}, which
	 * marks the body as read or failed according to the outcome.
	 *
	 * @throws IOException if reading from the stream fails or the body ends early
	 */
	protected DropOutcome dropContent() throws IOException {
		throw new UnsupportedOperationException("%s does not drop its content.".formatted(getClass().getSimpleName()));
	}

	/**
	 * Guards every access to the body's content. Exhaustive over {@link BodyState}, so a new state
	 * cannot be added without deciding what each access point does with it.
	 *
	 * @throws ReadingBodyException if reading the body failed earlier. The stream is dead; retrying it
	 *         would only produce a follow-up error hiding the original cause.
	 */
	private void requireReadable() {
		switch (state) {
			case Failed(var cause) -> throw cause;
			case Unread ignored -> requireContentRetained();
			case Read ignored -> requireContentRetained();
		}
	}

	/**
	 * @throws IllegalStateException if the content was streamed or discarded. It is gone, or only its
	 *         start is left in {@link #chunks}; returning that would pass a truncated body off as complete.
	 */
	protected void requireContentRetained() {
		switch (retention) {
			case RETAINED -> {}
			// Mostly a request body read in the response flow: it is sent without a copy with retries: 0.
			case STREAMED -> throw new IllegalStateException("Cannot read body after it was streamed without keeping a copy. With retries: 0 the request body is streamed to the backend; to use it in the response flow, read it in the request flow first.");
			case DISCARDED -> throw new IllegalStateException("Cannot read body after it was discarded.");
		}
	}

	/**
	 * The failure half of {@link #requireReadable()}, for subclasses that must not touch a dead stream
	 * but are reached on paths where streaming is legal.
	 *
	 * @throws ReadingBodyException if reading the body failed earlier.
	 */
	protected void throwIfFailed() {
		if (state instanceof Failed(var cause))
			throw cause;
	}

	/**
	 * Records that reading this body failed and notifies the observers.
	 * <p>
	 * The first failure wins: the recorded exception is never replaced and the observers are notified
	 * only once. Returns the exception so callers can write {@code throw fail(e);}.
	 */
	protected ReadingBodyException fail(IOException e) {
		if (state instanceof Failed(var cause))
			return cause;
		ReadingBodyException failure = new ReadingBodyException(e);
		state = new Failed(failure); // arm the latch before notifying, so a re-entering observer sees the failed state
		notifyBodyFailed(failure);
		return failure;
	}

	/**
	 * Like {@link #fail(IOException)}, for an {@link Error} or {@link RuntimeException} thrown while the body was
	 * consumed, e.g. by an observer that rejects a chunk: the position in the stream is unknown then, so the body must
	 * not be read on. If the body is read already, an observer threw it when it was told so. The stream is then
	 * positioned after the body, and the body stays read.
	 *
	 * @return the given throwable, so callers that catch a single type can write {@code throw failUnlessRead(e);}
	 */
	protected <T extends Throwable> T failUnlessRead(T e) {
		if (!isRead())
			fail(new IOException(e));
		return e;
	}

	private void notifyBodyFailed(ReadingBodyException e) {
		// bodyFailed is the last event: drop the observers (e.g. Connection, which holds the exchange) so a
		// failed body does not keep them reachable, as markAsRead() does. Iterate over a copy because
		// getObservers() exposes the list to code that could change it during the loop.
		List<MessageObserver> os = new ArrayList<>(observers);
		observers.clear();
		for (MessageObserver observer : os) {
			try {
				observer.bodyFailed(e);
			} catch (Error | Exception ex) {
				// must not mask the original exception: Connection.bodyFailed() may throw
				e.addSuppressed(ex);
				log.warn("Observer {} failed while handling a body read error.", observer, ex);
			}
		}
	}

	protected void markAsRead() {
		switch (state) {
			case Read ignored -> {
				return;
			}
			// A failed body never becomes read: bodyComplete must not follow bodyFailed.
			case Failed ignored -> {
				return;
			}
			case Unread ignored -> state = READ;
		}

		for (MessageObserver observer : observers)
			observer.bodyComplete(this);

		observers.clear();
	}

	/**
	 * @return whether reading the body failed. In that case {@link #isRead()} stays <code>false</code>
	 *         and accessing the content throws the recorded {@link ReadingBodyException}.
	 */
	public boolean hasFailed() {
		return state instanceof Failed;
	}

	/**
	 * @return the exception recorded when reading this body failed, or <code>null</code>. Useful to tell
	 *         which of an exchange's bodies a {@link ReadingBodyException} belongs to.
	 */
	public ReadingBodyException getObservedException() {
		return state instanceof Failed(var cause) ? cause : null;
	}

	/**
	 * Returns the body's content as a byte[] representation.
	 * <p>
	 * For example, getContent() might return a byte representation of
	 *
	 * <pre>
	 * Wikipedia in
	 *
	 * chunks.
	 * </pre>
	 *
	 * The return value does not differ whether "Transfer-Encoding: chunked" is
	 * used or not (see <a href="http://en.wikipedia.org/wiki/Chunked_transfer_encoding">Chunked Transfer Encoding</a>
	 * ), the example above is taken from there.
	 * <p>
	 * Please note that a new array is allocated when calling
	 * getContent(). If you do not need the body as one single byte[],
	 * you should therefore use {@link #getContentAsStream()} instead.
	 */
	public byte[] getContent() {
		requireReadable();
		read();
		long length = getLength();
		if (length > MAX_ARRAY_LENGTH)
			throw new BodyTooLargeException("Message body of " + length + " bytes is too large to load into memory (limit " + MAX_ARRAY_LENGTH + " bytes). Stream the message instead of calling getContent().");
		byte[] content = new byte[(int) length];
		int destPos = 0;
		for (Chunk chunk : chunks) {
			destPos = chunk.copyChunk(content, destPos);
		}
		return content;
	}

	public InputStream getContentAsStream() {
		requireReadable();
		read();
		return new BodyInputStream(chunks);
	}

	public void write(AbstractBodyTransferer out, boolean retainCopy) {
		// never (re-)transmit a body whose read failed: that would send a truncated body
		if (state instanceof Failed(var cause))
			throw cause;
		// nor one that was discarded: nothing or only its start is left, the header may announce more
		if (retention == Retention.DISCARDED)
			throw new IllegalStateException("Cannot write body after it was discarded.");
		try {
			if (!isRead() && !retainCopy) {
				if (wasStreamed())
					log.warn("Streaming the body twice will not work.");
				for (MessageObserver observer : observers)
					observer.bodyRequested(this);
				retention = Retention.STREAMED;
				writeStreamed(out);
				return;
			}

			writeAlreadyRead(out);
		} catch (IOException e) {
			throw new WritingBodyException(e);
		}
	}

	protected abstract void writeAlreadyRead(AbstractBodyTransferer out) throws IOException;

	/**
	 * Is called when there are no observers that need to read the body. Streams the body without reading it
	 */
	protected abstract void writeStreamed(AbstractBodyTransferer out);

	/**
	 * Warning: Calling this method will trigger reading the body from the client, disabling "streaming".
	 * Use {@link #isRead()} to determine wether the body already has been read, if necessary.
	 *
	 * @return the body's total length in bytes. This is the full byte count and may exceed
	 *         {@link #MAX_ARRAY_LENGTH}, i.e. it can be larger than a {@link #getContent()}
	 *         array could hold.
	 */
	public long getLength() {
		read();

		long length = 0;
		for (Chunk chunk : chunks) {
			length += chunk.getLength();
		}
		return length;
	}

	/**
	 * Returns a reconstruction of the over-the-wire byte sequence received.
	 * <p>
	 * When "Transfer-Encoding: chunked" is used (see
	 * <a href="http://en.wikipedia.org/wiki/Chunked_transfer_encoding">Chunked Transfer Encoding</a> ), the return
	 * value might be (to follow the example from Wikipedia) a byte representation of
	 *
	 * <pre>
	 * 4
	 * Wiki
	 * 5
	 * pedia
	 * E
	 *  in
	 *
	 * chunks.
	 * 0
	 * </pre>
	 */
	public byte[] getRaw() {
		read();
        try {
            return getRawLocal();
        } catch (IOException e) {
            throw fail(e);
        }
    }

	protected abstract byte[] getRawLocal() throws IOException;

	protected boolean hasRelevantObservers() {
		return observers.stream().anyMatch(o -> !(o instanceof NonRelevantBodyObserver));
	}

	/**
	 * Supposes UTF-8 encoding. Should therefore not be used
	 * for primary functionality.
	 */
	@Override
	public String toString() {
		if (chunks.isEmpty()) {
			return "";
		}
		try {
			return new String(getRaw(), UTF_8);
		} catch (ReadingBodyException e) {
			log.info("Error reading body: {}", e.getMessage());
			return "Error reading body: " + e.getMessage();
		}
	}

	public boolean isRead() {
		return state instanceof Read;
	}

	/**
	 * @return whether the body has neither been read completely nor failed
	 */
	boolean isUnread() {
		return state instanceof Unread;
	}

	/**
	 * Mutates the ArrayList observers without synchronization. Callers must only invoke
	 * it from the thread that owns the Body.
	 * @param observer MessageObserver to add
	 */
	public void addObserver(MessageObserver observer) {
		if (isRead()) {
			observer.bodyComplete(this);
			return;
		}
		if (state instanceof Failed(var cause)) {
			// the terminal event already happened: fire it immediately instead of registering an observer
			// that would never be called
			observer.bodyFailed(cause);
			return;
		}
		if (wasStreamed())
			log.warn("adding body observer after body was streamed.");
		observers.add(observer);
	}

	public List<MessageObserver> getObservers() {
		return observers;
	}

	public boolean wasStreamed() {
		return retention == Retention.STREAMED;
	}

	/**
	 * @return whether the content is kept in this body once it has been consumed. <code>false</code>
	 *         for a body that was streamed or discarded: observers that need its content must have
	 *         collected it from the chunks passed to them, see {@link BodyCollectingMessageObserver}.
	 */
	public boolean isContentRetained() {
		return retention == Retention.RETAINED;
	}

	public Header getTrailer() {
		return null;
	}

	/**
	 *
	 */
	public boolean setTrailer(Header trailer) {
		return false;
	}

	public boolean hasTrailer() {
		return false;
	}

	/**
	 * Removes the given fields from the trailer, now if it has been read already, else when it is read: they apply to
	 * the connection the message arrived on.
	 * A body without a trailer ignores them, and a trailer set with {@link #setTrailer(Header)} keeps them.
	 *
	 * @param fieldNames names of the fields, ignoring case
	 */
	public void removeFromTrailer(List<String> fieldNames) {
	}
}
