/* Copyright 2012 predic8 GmbH, www.predic8.com

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

   http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License. */

package com.predic8.membrane.core.multipart;

import com.predic8.membrane.core.http.BodyCollectingMessageObserver;
import com.predic8.membrane.core.http.InvalidContentTypeException;
import com.predic8.membrane.core.http.Header;
import com.predic8.membrane.core.http.Message;
import com.predic8.membrane.core.http.MessageException;
import com.predic8.membrane.core.http.MimeType;
import com.predic8.membrane.core.http.ReadingBodyException;
import com.predic8.membrane.core.util.EndOfStreamException;
import com.predic8.membrane.core.util.MessageUtil;
import com.predic8.membrane.core.util.xml.parser.HardenedStaxInputFactory;
import jakarta.mail.internet.ContentType;
import jakarta.mail.internet.ParseException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.annotation.concurrent.ThreadSafe;
import javax.xml.namespace.QName;
import javax.xml.stream.*;
import javax.xml.stream.events.Characters;
import javax.xml.stream.events.EndElement;
import javax.xml.stream.events.StartElement;
import javax.xml.stream.events.XMLEvent;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.Writer;
import java.util.HashMap;
import java.util.HashSet;

import static com.predic8.membrane.core.util.text.TextUtil.escapeControlCharsForLog;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.apache.commons.codec.binary.Base64.encodeBase64;
import static org.apache.commons.lang3.exception.ExceptionUtils.throwableOfType;

/**
 * Reassemble a multipart XOP message (see
 * <a href="http://en.wikipedia.org/wiki/XML-binary_Optimized_Packaging">XML-binary_Optimized_Packaging</a> and
 * <a href="http://www.w3.org/TR/xop10/">xop10</a> ) into one stream (that can be used for schema
 * validation, for example).
 */
@ThreadSafe
public class XOPReconstitutor {
	private static final Logger log = LoggerFactory.getLogger(XOPReconstitutor.class.getName());
	private static final String XOP_NAMESPACE_URI = "http://www.w3.org/2004/08/xop/include";

	/**
	 * @return the reassembled body of an XOP package, or the decoded body as it is if the message is not
	 * XOP or cannot be reassembled
	 * @throws InvalidContentTypeException if there are several Content-Type fields or the field cannot be
	 * parsed. It is unknown then whether the message is XOP, so there is no body to fall back to.
	 * @throws ReadingBodyException if the body cannot be read or decoded. Callers must pass both exceptions
	 * on instead of treating them as a verdict on the content.
	 */
	public InputStream reconstituteIfNecessary(Message message) {
		try {
			Message reconstitutedMessage = getReconstitutedMessage(message);
			if (reconstitutedMessage != null)
				return reconstitutedMessage.getBodyAsStream();
		} catch (MessageException e) {
			// Only a broken package leaves a body to fall back to.
			if (throwableOfType(e, XopReassemblyException.class) == null)
				throw e;
			// Invalid input from the sender; already logged where it is detected.
			log.debug("Falling back to the original body.", e);
		} catch (Exception e) {
			log.warn("", e);
		}
		return MessageUtil.getContentAsStream(message);
	}

	private XMLEventReader createEventReaderFromStream(InputStream is) throws XMLStreamException {
		return HardenedStaxInputFactory.inputFactory().createXMLEventReader(is);
	}

	/**
	 * @return reassembled SOAP message or null if message is not SOAP or not multipart
	 */
	public Message getReconstitutedMessage(Message message) throws ParseException, IOException, EndOfStreamException, XMLStreamException, FactoryConfigurationError {

		if(message == null)
			return null;

		ContentType contentType = contentType(message);
		if (contentType == null || contentType.getPrimaryType() == null)
			return null;
		if (!contentType.getPrimaryType().equals("multipart")
				|| !contentType.getSubType().equals("related"))
			return null;

		String type = contentType.getParameter("type");
		if (!"application/xop+xml".equals(type))
			return null;
		String start = contentType.getParameter("start");
		if (start == null)
			return null;
		String boundary = contentType.getParameter("boundary");
		if (boundary == null)
			return null;

		HashMap<String, Part> parts = splitById(message, boundary);
		Part startPart = parts.get(start);
		if (startPart == null)
			return null;

		ContentType innerContentType = startPartContentType(startPart);
		if (innerContentType == null
				|| !innerContentType.getPrimaryType().equals("application")
				|| !innerContentType.getSubType().equals("xop+xml"))
			return null;

		byte[] body = fillInXOPParts(startPart.getInputStream(), parts, message);

		Message m = new Message(){
			@Override
			protected void parseStartLine(InputStream in) {
				throw new RuntimeException("not implemented.");
			}

			@Override
			public String getStartLine() {
				throw new RuntimeException("not implemented.");
			}

			@Override
			public <T extends Message> T createSnapshot(Runnable bodyUpdatedCallback, BodyCollectingMessageObserver.Strategy strategy, long limit) {
				throw new RuntimeException("not implemented.");
			}

			@Override
			public boolean shouldNotContainBody() {
				return false;
			}

			@Override
			protected String getMessageType() {
				return "message";
			}
		};
		m.setBodyContent(body);

		String reconstitutedContentType = innerContentType.getParameter("type");
		if (reconstitutedContentType != null)
			m.getHeader().add(Header.CONTENT_TYPE, reconstitutedContentType);

		return m;
	}

	/**
	 * Splits the multipart message and indexes parts by Content-ID for XOP lookup.
	 *
	 * @throws ReadingBodyException if the package is malformed or uses an unsupported part encoding, with a
	 * {@link XopReassemblyException} as cause, or if reading the body failed
	 */
	private HashMap<String, Part> splitById(Message message, String boundary) {
		HashMap<String, Part> byId = new HashMap<>();
		try {
			for (Part part : MultipartUtil.split(message, boundary)) {
				String id = part.getContentID();
				if (id != null) {
					byId.put(id, part);
				}
			}
		} catch (IOException e) {
			log.info("Could not split XOP package: {}", escapeControlCharsForLog(e.getMessage()));
			// A chunked body reports its transport failure as an IOException, too. That is not a broken package.
			if (message.getBody().hasFailed())
				throw new ReadingBodyException(e, message);
			throw new ReadingBodyException(new XopReassemblyException(
					"XOP package is malformed: %s".formatted(escapeControlCharsForLog(e.getMessage())), e), message);
		}
		return byId;
	}

	/**
	 * @return the Content-Type of the message, or null if it has none, or if only its parameters do not
	 * parse and its type alone tells the content, as for <code>application/soap+xml; action=http://x/y</code>
	 * with an unquoted action (see {@link MimeType#isParsable(String)}). Such content is not XOP, which is
	 * multipart and needs its parameters.
	 * @throws InvalidContentTypeException if there are several Content-Type fields, even identical ones: a
	 * second field may declare XOP, which a recipient that keeps the last field reassembles. Also if the
	 * header cannot be parsed otherwise. That is a failure of the message, not a sign that it is not XOP:
	 * its charset and media type, read from the same header, are unknown.
	 */
	private static ContentType contentType(Message message) {
		if (message.getHeader().getNumberOf(Header.CONTENT_TYPE) > 1) {
			final var failure = new InvalidContentTypeException(message.getHeader().getContentType(),
					new ParseException("several Content-Type fields"), message);
			log.info("{}", failure.getMessage());
			throw failure;
		}
		try {
			return message.getHeader().getContentTypeObject();
		} catch (ParseException e) {
			if (!message.getHeader().isContentTypeAmbiguous())
				return null;
			final var failure = new InvalidContentTypeException(message.getHeader().getContentType(), e, message);
			log.info("{}", failure.getMessage());
			throw failure;
		}
	}

	/**
	 * @return the Content-Type of the start part, or null if it has none or it cannot be parsed. Such
	 * a part is not an XOP root part, so the package is left as it is, as for any other type.
	 */
	private static ContentType startPartContentType(Part startPart) {
		final var contentType = startPart.getHeader().getContentType();
		if (contentType == null)
			return null;
		try {
			return new ContentType(contentType);
		} catch (ParseException e) {
			log.debug("Start part of XOP package has an unparsable Content-Type.", e);
			return null;
		}
	}

	private byte[] fillInXOPParts(InputStream inputStream,
			HashMap<String, Part> parts, Message source) throws XMLStreamException, FactoryConfigurationError {
		ByteArrayOutputStream baos = new ByteArrayOutputStream();
		XMLEventWriter writer = XMLOutputFactory.newInstance().createXMLEventWriter(baos);

		try {
			XMLEventReader parser = createEventReaderFromStream(inputStream);

			boolean xopIncludeOpen = false;
			final var included = new HashSet<String>();

			while (parser.hasNext()) {
				XMLEvent event = parser.nextEvent();

				if (event instanceof StartElement start) {
					if (XOP_NAMESPACE_URI.equals(start.getName().getNamespaceURI()) &&
							start.getName().getLocalPart().equals("Include")) {
						final var hrefAttribute = start.getAttributeByName(new QName("href"));
						if (hrefAttribute == null) {
							log.info("xop:Include without href attribute.");
							throw new ReadingBodyException(new XopReassemblyException("xop:Include without href attribute."), source);
						}
						String href = hrefAttribute.getValue();

						if (href.startsWith("cid:"))
							href = href.substring(4);

						Part p = parts.get("<" + href + ">");
						if (p == null) {
							log.info("Did not find multipart with id {}.", escapeControlCharsForLog(href));
							throw new ReadingBodyException(new XopReassemblyException(
									"Did not find multipart with id %s.".formatted(escapeControlCharsForLog(href))), source);
						}
						// SOAP 1.2 MTOM 4.3.1.1: an extracted part MUST NOT be referenced by more than one
						// xop:Include. Inlining it again for every reference would let a small package
						// expand without bound; with distinct references the output stays linear in the input.
						if (!included.add(href)) {
							log.info("Multipart with id {} is referenced more than once.", escapeControlCharsForLog(href));
							// Attribute invalid input to its sender, even when decoded in the opposite flow.
							throw new ReadingBodyException(new XopReassemblyException(
									"Multipart with id %s is referenced more than once.".formatted(escapeControlCharsForLog(href))), source);
						}

						writer.add(base64CharactersEvent(p.getBody()));
						xopIncludeOpen = true;
						continue;
					}
				} else if (event instanceof EndElement start) {
					if (XOP_NAMESPACE_URI.equals(start.getName().getNamespaceURI()) &&
							start.getName().getLocalPart().equals("Include") &&
							xopIncludeOpen) {
						xopIncludeOpen = false;
						continue;
					}
				}

				writer.add(event);
			}
			writer.flush();
		} catch (XMLStreamException e) {
			log.info("Start part of XOP package is not well-formed XML: {}", escapeControlCharsForLog(e.getMessage()));
			throw new ReadingBodyException(new XopReassemblyException("Start part of XOP package is not well-formed XML."), source);
		}
		return baos.toByteArray();
	}

	/** Wraps raw bytes as a base64-encoded XML Characters event for XOP inlining. */
	private static Characters base64CharactersEvent(byte[] data) {
		// Encode once up front: getData() may be called repeatedly by the XMLEventWriter,
		// and re-encoding on each call would needlessly repeat the work for large parts.
		String encoded = new String(encodeBase64(data), UTF_8);
		return new Characters() {
			@Override public String getData()             { return encoded; }
			@Override public boolean isCharacters()       { return true; }
			@Override public boolean isWhiteSpace()       { return false; }
			@Override public boolean isCData()            { return false; }
			@Override public boolean isIgnorableWhiteSpace() { return false; }
			@Override public int getEventType()           { return CHARACTERS; }
			@Override public Characters asCharacters()    { return this; }
			@Override public boolean isStartElement()     { return false; }
			@Override public boolean isEndElement()       { return false; }
			@Override public boolean isStartDocument()    { return false; }
			@Override public boolean isEndDocument()      { return false; }
			@Override public boolean isAttribute()        { return false; }
			@Override public boolean isNamespace()        { return false; }
			@Override public boolean isEntityReference()  { return false; }
			@Override public boolean isProcessingInstruction() { return false; }
			@Override public QName getSchemaType()        { return null; }
			@Override public Location getLocation()       { return null; }
			@Override public StartElement asStartElement() { return null; }
			@Override public EndElement asEndElement()    { return null; }
			@Override public void writeAsEncodedUnicode(Writer writer) {
				throw new UnsupportedOperationException();
			}
		};
	}

}
