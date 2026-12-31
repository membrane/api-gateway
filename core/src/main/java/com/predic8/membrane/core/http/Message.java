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

import com.predic8.membrane.core.multipart.XOPReconstitutor;
import com.predic8.membrane.core.util.EndOfStreamException;
import com.predic8.membrane.core.util.HttpUtil;
import com.predic8.membrane.core.util.MessageUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.stream.Stream;

import static com.predic8.membrane.annot.Constants.CRLF;
import static com.predic8.membrane.annot.Constants.CRLF_BYTES;
import static com.predic8.membrane.core.http.BodyLengthCheck.TOO_LONG;
import static com.predic8.membrane.core.http.BodyLengthCheck.WITHIN;
import static com.predic8.membrane.core.http.Header.*;
import static com.predic8.membrane.core.util.ContentTypeDetector.EffectiveContentType.HTML;
import static com.predic8.membrane.core.util.ContentTypeDetector.detectEffectiveContentType;
import static com.predic8.membrane.core.util.StringList.parseToList;
import static com.predic8.membrane.core.util.text.StringUtil.maskNonPrintableCharacters;
import static com.predic8.membrane.core.util.text.StringUtil.truncateAfter;
import static com.predic8.membrane.core.util.text.TextUtil.getCharset;

/**
 * A HTTP message (request or response).
 */
public abstract class Message {

	private static final Logger log = LoggerFactory.getLogger(Message.class.getName());

	private static final XOPReconstitutor xopr = new com.predic8.membrane.core.multipart.XOPReconstitutor();

	protected Header header;

	/**
	 * The body should never be null.
	 */
	protected AbstractBody body = new EmptyBody();

	protected String version = "1.1";

	private boolean released = false;

	private String errorMessage = "";

	public Message() {
		header = new Header();
	}

	/**
	 * If the message is HTTP 1.1 but the header has no information about the
	 * content length, then an assumption is made that after the body the server
	 * will send an EOF. So the body is read till end of the stream
	 * See <a href="http://www.ietf.org/rfc/rfc2145.txt">http://www.ietf.org/rfc/rfc2145.txt</a>
	 *
	 * @param createBody Disable the creation of a body. Used for HTTP 100 Connection requests and CONNECT.
	 */
	public void read(InputStream in, boolean createBody) throws IOException, EndOfStreamException {
		parseStartLine(in);
		header = new Header(in);

		if (createBody)
			createBody(in);
	}

	/**
	 * Removes the fields the <code>Connection</code> header names, as RFC 9110, section 7.6.1 asks of an
	 * intermediary: from the header now, see {@link Header#removeFieldsNamedInConnection()}, and from the trailer of a
	 * chunked body when it is read, together with the fixed hop-by-hop fields (see {@link Header#HOP_BY_HOP_HEADERS}).
	 * Call it when the message arrives.
	 */
	public void removeFieldsNamedInConnection() {
		body.removeFromTrailer(Stream.concat(header.getSingleValues(CONNECTION), HOP_BY_HOP_HEADERS.stream())
				.filter(name -> !name.isEmpty())
				.toList());
		header.removeFieldsNamedInConnection();
	}

	public void readBody() throws IOException {
		body.read();
	}

	public void discardBody() {
        try {
            body.discard();
        } catch (ReadingBodyException e) {
            log.debug("Error discarding body ({}). Can be ignored.", e.getMessage());
        }
    }

	/**
	 * Empties the body of the message.
	 * This method ensures the message contents accurately reflect a state where there is no body,
	 * and updates the headers accordingly to maintain consistency.
	 */
	public void emptyBody() {
        try {
            if (isBodyEmpty())
                return;
        } catch (ReadingBodyException e) {
            log.debug("", e);
        }
        discardBody(); // Read body before we replace it. Maybe there is one but it is not read
        body = new EmptyBody();
        header.removeFields(CONTENT_LENGTH);
        header.removeFields(CONTENT_TYPE);
        header.removeFields(CONTENT_ENCODING);
		header.removeFields(TRANSFER_ENCODING);
    }

	public AbstractBody getBody() {
		return body;
	}

	/**
	 * <p>Probably you want to use {@link #getBodyAsStreamDecoded()} instead:</p>
	 *
	 * <p>Transfer-Encodings (e.g. chunking) have been unapplied, but Content-Encodings (e.g. gzip) have <b>not</b>.</p>
	 *
	 * <p>Returns the body as a stream.</p>
	 *
	 * <p>Supports streaming: The HTTP message does not have to be completely received yet for this method to return.</p>
	 *
	 * @see AbstractBody#getContentAsStream()
	 */
	public InputStream getBodyAsStream() throws ReadingBodyException {
		return body.getContentAsStream();
	}

	/**
	 * <p>Returns the logical body content as a stream, with supported Content-Encodings
	 * (gzip, deflate, Brotli) removed. Transfer-Encodings (e.g. chunking) have already been removed.</p>
	 *
	 * <p>Reassembles supported XOP/MTOM multipart packages into XML, replacing {@code xop:Include}
	 * elements with base64-encoded attachment content. Unlike this method,
	 * {@link #getBodyAsStringDecoded()} leaves the multipart package intact.</p>
	 *
	 * <p>Supports streaming where the decoding path allows it.</p>
	 */
	public InputStream getBodyAsStreamDecoded() throws ReadingBodyException {
		try {
			Message m = xopr.getReconstitutedMessage(this);
			if (m != null)
				return m.getBodyAsStream(); // we know decoding is not necessary any more
			return MessageUtil.getContentAsStream(this);
		} catch (MessageException e) {
			throw e;
		} catch (Exception e) {
			log.error("Could not decode body stream", e);
			throw new RuntimeException("Could not decode body stream", e);
		}
	}

	/**
	 * <p>Returns the body as a String, with supported Content-Encodings (gzip, deflate, Brotli)
	 * removed and bytes converted using {@link #getCharsetOrDefault()}.
	 * Transfer-Encodings (e.g. chunking) have already been removed.</p>
	 *
	 * <p>Does not reassemble XOP/MTOM: the result contains the multipart package, including MIME
	 * boundaries and attachment parts. Use {@link #getBodyAsStreamDecoded()} to obtain the
	 * reassembled XML with attachment content inlined as base64.</p>
	 *
	 * <p>Blocks until the body has been fully received and allocates a String for the whole body.
	 * Prefer {@link #getBodyAsStreamDecoded()} for performance-sensitive consumers or to avoid
	 * allocating the whole decoded body in memory where streaming is supported.</p>
	 *
	 * @return the message's body as a Java String.
	 */
	public String getBodyAsStringDecoded() throws ReadingBodyException {
		try {
			return new String(MessageUtil.getContent(this), getCharsetOrDefault());
		} catch (Exception e) {
			throw new ReadingBodyException(e);
		}
	}

	/**
	 * Checks that the body is at most {@code maxLength} bytes long, as received and, for a Content-Encoding
	 * Membrane decodes (gzip, deflate, Brotli), also once decoded. The body is read into memory for the
	 * check, up to the limit, and stays as received: compressed, with its header fields unchanged.
	 * <p>
	 * A body whose {@linkplain AbstractBody#getDeclaredLength() declared length} is within the limit and
	 * that is not decoded is not read: it is passed on as it arrives. Any other Content-Encoding and an
	 * XOP/MTOM package are limited by the bytes received. See {@link AbstractBody#readUpTo(long)} for what
	 * happens to a body that is longer.
	 *
	 * @throws ReadingBodyException if reading or decoding the body fails, or reading it failed earlier
	 * @throws IllegalStateException if the body was discarded
	 */
	public BodyLengthCheck checkBodyLength(long maxLength) {
		final var declaredLength = body.getDeclaredLength();
		// Only an unread body is vouched for by its declared length: a failed or discarded one is not usable.
		if (body.isUnread() && !isContentEncodingDecoded() && declaredLength != -1 && declaredLength <= maxLength)
			return WITHIN;

		final var check = body.readUpTo(maxLength);
		// An empty body is not decoded: one labelled gzip, e.g. a HEAD response, would fail to.
		if (check == TOO_LONG || !isContentEncodingDecoded() || body.getLength() == 0)
			return check;

		return isDecodedLongerThan(maxLength) ? TOO_LONG : WITHIN;
	}

	/**
	 * Decodes the body, which is in memory by now, only to count its bytes.
	 */
	private boolean isDecodedLongerThan(long maxLength) {
		try (final var decoded = MessageUtil.getContentAsStream(this)) {
			final var buffer = new byte[8192];
			long length = 0;
			int n;
			while ((n = decoded.read(buffer)) != -1) {
				length += n;
				if (length > maxLength)
					return true;
			}
			return false;
		} catch (IOException e) {
			throw new ReadingBodyException(e, this);
		}
	}

	/**
	 * Sets the body, leaving the header alone. The caller is responsible for <tt>Content-Length</tt>,
	 * <tt>Content-Encoding</tt> and <tt>Transfer-Encoding</tt> still describing the new body — pass it
	 * to {@link #setBodyContent(AbstractBody)} instead to have that done.
	 */
	public void setBody(AbstractBody b) throws ReadingBodyException {
		discardBody(); // Make sure remaining bytes are read from original body's input stream
		body = b;
	}

	/**
	 * Sets the body. Also adjusts the header fields (<tt>Content-Length</tt>, <tt>Content-Encoding</tt>, <tt>Transfer-Encoding</tt>).
	 */
	public void setBodyContent(byte[] content) throws ReadingBodyException {
		setBodyContent(new Body(content));
	}

	/**
	 * Sets the body. Also adjusts the header fields (<tt>Content-Length</tt>, <tt>Content-Encoding</tt>, <tt>Transfer-Encoding</tt>).
	 * <p>
	 * The body must already be materialized, since its length is written into the header: passing a
	 * streaming {@link Body} would buffer the whole stream. Use {@link #setBody(AbstractBody)} for those.
	 */
	public void setBodyContent(AbstractBody b) throws ReadingBodyException {
		setBody(b);
		header.removeFields(CONTENT_ENCODING);
		header.removeFields(TRANSFER_ENCODING);
		header.setContentLength(b.getLength());
	}

	/**
	 * @return "request" or "response", named in rejection messages
	 */
	protected abstract String getMessageType();

	/**
	 * Rejects a message whose <tt>Transfer-Encoding</tt> or <tt>Content-Length</tt> does not frame its
	 * body unambiguously, or whose transfer coding Membrane cannot decode. Call before a body is
	 * selected.
	 * <p>
	 * The order matters: a message whose framing is invalid is rejected for that, and only a correctly
	 * framed message is rejected for its coding, so the peer gets 400 instead of 501 for a smuggling
	 * attempt.
	 *
	 * @throws UnsupportedTransferCodingException if a transfer coding other than <tt>chunked</tt> is present
	 * @throws MalformedHeaderException if the framing is invalid
	 */
	protected void rejectInvalidFraming() throws MalformedHeaderException {
		rejectIfBodyLengthUndeterminable();
		rejectIfChunkedWithContentLength();
		rejectIfTransferCodingUnsupported();
	}

	/**
	 * RFC 9112 &sect;6.3: if a <tt>Transfer-Encoding</tt> is present and <tt>chunked</tt> is not the
	 * final coding, the body length cannot be determined. Falling back to reading until EOF would
	 * let gateway and backend disagree on where the message ends - the desynchronization that
	 * request smuggling and response splitting rely on - so the message is rejected before a body
	 * is selected.
	 * <p>
	 * A field line without a value carries no coding and therefore does not end in "chunked"
	 * either, so it is rejected as well. That needs {@link Header#getValuesAsString(String)}: it
	 * tells a present empty field apart from an absent one, which
	 * {@link Header#getNormalizedValue(String)} reports as null in both cases.
	 */
	private void rejectIfBodyLengthUndeterminable() throws MalformedHeaderException {
		String transferEncoding = header.getValuesAsString(TRANSFER_ENCODING);
		if (transferEncoding == null || header.isChunked())
			return;

		final String maskedTransferEncoding = maskNonPrintableCharacters(truncateAfter(transferEncoding, 80));
		log.info("Transfer-Encoding \"{}\" does not end in \"chunked\". The body length of the {} cannot be determined; rejecting to prevent a desynchronized connection.", maskedTransferEncoding, getMessageType());
		throw new MalformedHeaderException("Transfer-Encoding \"%s\" does not end in \"chunked\". The body length of the %s cannot be determined; rejecting to prevent a desynchronized connection."
				.formatted(maskedTransferEncoding, getMessageType()));
	}

	/**
	 * A message that is chunked-framed and also carries a <tt>Content-Length</tt> is a classic
	 * smuggling vector: RFC 9112 &sect;6.1 allows a server to reject such a request, and &sect;6.3
	 * says such a message ought to be handled as an error. Framing it by either header lets gateway
	 * and peer disagree on where the body ends - e.g. {@link Request#shouldNotContainBody()} checks
	 * the <tt>Content-Length</tt> first, so "Content-Length: 0" would leave the chunked bytes on the
	 * connection, to be parsed as the next request.
	 * <p>
	 * Call after {@link #rejectIfBodyLengthUndeterminable()}, so any <tt>Transfer-Encoding</tt>
	 * left at this point ends in <tt>chunked</tt>.
	 */
	private void rejectIfChunkedWithContentLength() throws MalformedHeaderException {
		if (!header.hasContentLength() || !header.isChunked())
			return;

		String message = "The %s has both Content-Length and Transfer-Encoding. Rejecting to prevent a desynchronized connection."
				.formatted(getMessageType());
		log.info(message);
		throw new MalformedHeaderException(message);
	}

	/**
	 * Membrane decodes only the <tt>chunked</tt> transfer coding. Any other coding, e.g.
	 * <tt>gzip, chunked</tt> (RFC 9112 &sect;7), would be left on the body: plugins would read the
	 * coded bytes as content, and an HTTP/2 peer, which has no <tt>Transfer-Encoding</tt>
	 * (RFC 9113 &sect;8.2.2), would get them as content. So such a message is rejected; RFC 9112
	 * &sect;6.1 says a server SHOULD answer a request with a transfer coding it does not understand
	 * with 501.
	 * <p>
	 * <tt>chunked</tt> applied more than once is a coding Membrane understands but the sender must
	 * not produce (RFC 9112 &sect;7.1); decoding it once would leave the inner chunked framing in the
	 * content. It is rejected as malformed.
	 *
	 * @throws UnsupportedTransferCodingException if a coding other than <tt>chunked</tt> is present
	 * @throws MalformedHeaderException if <tt>chunked</tt> is applied more than once
	 */
	private void rejectIfTransferCodingUnsupported() throws MalformedHeaderException {
		final var transferEncoding = header.getNormalizedValue(TRANSFER_ENCODING);
		if (transferEncoding == null)
			return;

		final var codings = parseToList(transferEncoding);
		final var chunkedOnly = codings.stream().allMatch(CHUNKED::equalsIgnoreCase);
		if (chunkedOnly && codings.size() == 1)
			return;

		final var maskedTransferEncoding = maskNonPrintableCharacters(truncateAfter(transferEncoding, 80));
		if (chunkedOnly) {
			final var message = "The %s has Transfer-Encoding \"%s\", which applies \"chunked\" more than once. Rejecting it."
					.formatted(getMessageType(), maskedTransferEncoding);
			log.info(message);
			throw new MalformedHeaderException(message);
		}
		log.info("The {} has Transfer-Encoding \"{}\". Membrane decodes only \"chunked\"; rejecting it.", getMessageType(), maskedTransferEncoding);
		throw new UnsupportedTransferCodingException("The %s has Transfer-Encoding \"%s\". Membrane decodes only \"chunked\"."
				.formatted(getMessageType(), maskedTransferEncoding));
	}

	protected void createBody(InputStream in) throws IOException {
		log.debug("createBody");

		if (endsAfterHeaderFields()) {
			log.debug("empty body created");
			body = new EmptyBody();
			return;
		}

		if (isHTTP10()) {
			body = new Body(in, header.getContentLength());
			return;
		}

		if (header.isChunked()) {
			body = new ChunkedBody(in);
			return;
		}

		if (!isKeepAlive()  || header.hasContentLength() || header.isProxyConnectionClose()) {
			body = new Body(in, header.getContentLength());
			return;
		}

		log.debug("Message has no content-length: {}",this);

		if (this instanceof Request req && (req.isOPTIONSRequest())) {
			// OPTIONS without Transfer-Encoding and Content-Length has no body,
			// see http://www.ietf.org/rfc/rfc2616.txt section 9.2
			body = new EmptyBody();
			return;
		}

		// Message is HTTP 1.1 but the header has no information about the content length.
		// An assumption is made that after the body the server will send EOF. So the body is read till end of the stream
		// See http://www.ietf.org/rfc/rfc2145.txt
		body = new Body(in);
	}

	abstract protected void parseStartLine(InputStream in) throws IOException, EndOfStreamException;

	public Header getHeader() {
		return header;
	}

	/**
	 *preserve synchronized keyword, notify method is called
	 */
	public synchronized void release() {
		notify();
		released = true;
	}

	public void setHeader(Header srcHeader) {
		header = srcHeader;
	}

	public final void write(OutputStream out, boolean retainBody) throws IOException {
		final boolean writeBody = prepareBodyForWrite();
		final boolean chunked = header.isChunked();

		if (writeBody)
			removeContentLengthIfChunked();

		writeHead(out);

		if (header.is100ContinueExpected()) {
			out.flush();
			return;
		}

		// A client stops reading after the header fields; a body written anyway would desync keep-alive.
		// Still consume it: that is what frees the connection it is read from.
		if (!writeBody) {
			out.flush();
			discardBody();
			return;
		}

		body.write(chunked ? new ChunkedBodyTransferer(out) : new PlainBodyTransferer(out), retainBody);

		out.flush();
	}

	/**
	 * Writes the start line and the header fields, but not the body: for a response to a HEAD request, which the
	 * client ends after the header fields, whatever they announce (RFC 9110 §9.3.2, RFC 9112 §6.3). The framing
	 * fields stay, because they describe the content a GET gets. The body is still consumed, as in
	 * {@link #write(OutputStream, boolean)} for a message that must not have one.
	 */
	public final void writeWithoutBody(OutputStream out) throws IOException {
		if (prepareBodyForWrite())
			removeContentLengthIfChunked();

		writeHead(out);
		out.flush();
		discardBody();
	}

	/**
	 * RFC 9112 §6.2: a sender must not send Content-Length in a message with Transfer-Encoding, and a
	 * receiver - Membrane included, see rejectIfChunkedWithContentLength - may reject one that has both.
	 * setBodyContent keeps the two consistent, but not every path goes through it: Http2Client presets
	 * chunked on a backend response and then adds the backend's content-length, and setBody or plain
	 * header edits leave the framing fields to the caller.
	 */
	private void removeContentLengthIfChunked() {
		if (header.isChunked())
			header.removeFields(CONTENT_LENGTH);
	}

	private void writeHead(OutputStream out) throws IOException {
		writeStartLine(out);
		header.write(out);
		out.write(CRLF_BYTES);
	}

	/**
	 * Called by {@link #write(OutputStream, boolean)} and {@link #writeWithoutBody(OutputStream)} before the header
	 * is written.
	 *
	 * @return false if the body must not go on the wire. The implementation then adjusts the framing
	 *         header fields to match; the body is still consumed.
	 */
	protected boolean prepareBodyForWrite() {
		return true;
	}

	/**
	 * The start line supposedly only contains ASCII characters. But since
	 * {@link HttpUtil#readLine(InputStream)} converts the input byte-by-byte
	 * to char-by-char, we use ISO-8859-1 for output.
	 */
	public void writeStartLine(OutputStream out) throws IOException {
		out.write(getStartLine().getBytes(StandardCharsets.ISO_8859_1));
	}

	public abstract String getStartLine();

	public boolean isHTTP11() {
		return version.equalsIgnoreCase("1.1");
	}

	public boolean isHTTP10() {
		return version.equalsIgnoreCase("1.0");
	}

	public String getVersion() {
		return version;
	}

	public void setVersion(String version) {
		this.version = version;
	}


	@Override
	public String toString() {
		return getStartLine() + header.toString() + CRLF + body.toString();
	}

	public boolean isKeepAlive() {
		if (isHTTP10())
			return false;
		return !header.isConnectionClose() && !header.isProxyConnectionClose();
	}

	public String getErrorMessage() {
		return errorMessage;
	}

	public void setErrorMessage(String errorMessage) {
		this.errorMessage = errorMessage;
	}

	public String getName() {
		return "message";
	}

	/**
	 * Whether the message is known to have no content, judged from its Content-Length or a body that was
	 * already read. Never reads the body, so it neither waits for the sender nor stops the body from being
	 * streamed.
	 * <p>
	 * <code>false</code> can also mean that it is not known yet: an unread body that is chunked or ends with
	 * the connection does not announce its length. Code that reads the body anyway should use
	 * {@link #isEmptyOnceRead()}.
	 *
	 * @throws ReadingBodyException if the length of the body cannot be determined
	 */
	public boolean isBodyEmpty() throws ReadingBodyException {
		if (header.hasContentLength())
			return header.getContentLength() == 0;

		if (getBody().isRead()) {
			return getBody().getLength() == 0;
        }

		return getBody() instanceof EmptyBody;
	}

	/**
	 * Whether the message has no content, for a caller that reads the body anyway. Unlike
	 * {@link #isBodyEmpty()}, this also recognises an empty body that did not announce its length: it reads
	 * the body completely into memory to tell. Do not use it for a body that should be streamed, e.g. an
	 * event stream.
	 * <p>
	 * Content that is only empty once its Content-Encoding is removed does not count as empty.
	 *
	 * @throws ReadingBodyException if the body cannot be read completely
	 */
	public boolean isEmptyOnceRead() throws ReadingBodyException {
		return isBodyEmpty() || getBody().getLength() == 0;
	}

	public abstract boolean shouldNotContainBody();

	/**
	 * @return true if a message read from the wire ends with the empty line after the header fields,
	 *         whatever Content-Length or Transfer-Encoding says
	 */
	protected boolean endsAfterHeaderFields() {
		return shouldNotContainBody();
	}

	public boolean isImage() {
		return MimeType.isImage(getHeader().getContentType());
	}

	/**
	 * @return true if the message has a media type of image/*, audio/*, video/*, octect-stream, or application/octet-stream
	 */
	public boolean isBinary() {
		return MimeType.isBinary(getHeader().getContentType());
	}

	public boolean isXML() {
        return MimeType.isXML(getHeader().getContentType());
	}

	public boolean isJSON() {
		return MimeType.isJson(getHeader().getContentType());
	}

	public boolean isHTML() {
		if (header.getContentType() == null)
			return false;
		return detectEffectiveContentType(this) == HTML;
	}

	/**
	 * Whether {@link #getBodyAsStreamDecoded()} yields something other than the body's own bytes:
	 * a Content-Encoding (gzip, deflate, br) or a multipart body that XOP reassembles.
	 * <p>
	 * Deliberately conservative — it asks whether an encoding is present at all rather than
	 * enumerating the ones currently supported, so that an encoding added later is reported as
	 * encoded rather than silently treated as plain.
	 */
	public boolean isEncoded() {
		return !header.getContentCodings().isEmpty() || header.isMultipart();
	}

	/**
	 * True for "gzip" and, as RFC 9110 8.4.1.3 asks of recipients, its legacy alias "x-gzip".
	 */
	public boolean isGzip() {
		final var coding = getSoleContentCoding();
		return "gzip".equalsIgnoreCase(coding) || "x-gzip".equalsIgnoreCase(coding);
	}

	public boolean isDeflate() {
		return "deflate".equalsIgnoreCase(getSoleContentCoding());
	}

	public boolean isBrotli() {
		return "br".equalsIgnoreCase(getSoleContentCoding());
	}

	/**
	 * Membrane decodes a body only if exactly one content coding was applied to it. Several codings,
	 * e.g. <tt>gzip, br</tt> or <tt>Content-Encoding: gzip</tt> plus <tt>Content-Encoding: br</tt>,
	 * are treated like a coding Membrane does not decode.
	 *
	 * @return the only content coding, or null if there is none or more than one
	 */
	private String getSoleContentCoding() {
		final var codings = header.getContentCodings();
		return codings.size() == 1 ? codings.getFirst() : null;
	}

	/**
	 * Whether {@link MessageUtil#getContentAsStream(Message)} and {@link MessageUtil#getContent(Message)}
	 * decode this message's Content-Encoding. For any other coding they return the encoded bytes.
	 */
	public boolean isContentEncodingDecoded() {
		return isGzip() || isDeflate() || isBrotli();
	}

	/**
	 * Tries to use the messages header to get the encoding to build a Charset.
	 * Uses default of TextUtil if not possible
	 * @return Charset of the message or default charset if not found in header
	 */
	public Charset getCharsetOrDefault() {
		return getCharset(header.getCharset());
	}

	public void addObserver(MessageObserver observer) {
		body.addObserver(observer);
	}

	public int estimateHeapSize() {
		return 100 +
				(header != null ? header.estimateHeapSize() : 0) +
				(body != null ? body.isRead() ? (int) Math.min(Integer.MAX_VALUE, body.getLength()) : 0 : 0) +
				(errorMessage != null ? 2*errorMessage.length() : 0);
	}

    public abstract <T extends Message> T createSnapshot(Runnable bodyUpdatedCallback, BodyCollectingMessageObserver.Strategy strategy, long limit) throws Exception;

	public <T extends Message> T createMessageSnapshot(T result, Runnable bodyUpdatedCallback, BodyCollectingMessageObserver.Strategy strategy, long limit) {
		result.setHeader(new Header(this.getHeader()));
		result.setErrorMessage(this.getErrorMessage());
		result.setReleased(this.isReleased());

		addObserver(new SnapshottingObserver<>(strategy, limit, result, bodyUpdatedCallback));

		return result;
	}

	public boolean isReleased() {
		return released;
	}

	public void setReleased(boolean released) {
		this.released = released;
	}

	/**
	 * Checks if the message is a stream of events or notifications instead of a contained message.
	 * @return true if the message is a stream, false if it is a contained message.
	 */
	public boolean isStream() {
		var contentType = getHeader().getContentType();
		if (contentType == null)
			return false;
		var lt = contentType.toLowerCase();
		return lt.contains("event-stream") ||
				lt.contains("ndjson") ||
				lt.contains("jsonlines") ||
				lt.contains("stream+json");
	}

    public boolean containsObserver(MessageObserver obs){
		return body.observers.contains(obs);
	}

	private static class SnapshottingObserver<T extends Message> extends BodyCollectingMessageObserver {
		private final T result;
		private final Runnable bodyUpdatedCallback;

		public SnapshottingObserver(Strategy strategy, long limit, T result, Runnable bodyUpdatedCallback) {
			super(strategy, limit);
			this.result = result;
			this.bodyUpdatedCallback = bodyUpdatedCallback;
		}

		@Override
		public void bodyRequested(AbstractBody body) {

		}

		@Override
		public void bodyComplete(AbstractBody body2) {
			try {
				result.setBody(getBody(body2));
			} catch (ReadingBodyException e) {
				throw new RuntimeException(e);
			}
			try {
				bodyUpdatedCallback.run();
			} catch (Exception e) {
				throw new RuntimeException(e);
			}
		}
	}
}
