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

package com.predic8.membrane.core.interceptor.schemavalidation;

import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.http.Message;
import com.predic8.membrane.core.http.MessageException;
import com.predic8.membrane.core.http.Response;
import com.predic8.membrane.core.interceptor.Interceptor;
import com.predic8.membrane.core.interceptor.Outcome;
import com.predic8.membrane.core.multipart.XOPReconstitutor;
import com.predic8.membrane.core.resolver.ResolverMap;
import com.predic8.membrane.core.util.ConfigurationException;
import com.predic8.membrane.core.util.xml.parser.HardenedSaxParser;
import org.apache.commons.text.StringEscapeUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.BeanFactory;
import org.w3c.dom.Document;
import org.xml.sax.InputSource;

import javax.xml.stream.XMLEventReader;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.events.StartElement;
import javax.xml.stream.events.XMLEvent;
import javax.xml.transform.*;
import javax.xml.transform.dom.DOMResult;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import javax.xml.transform.stream.StreamSource;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.concurrent.atomic.AtomicLong;

import static com.predic8.membrane.core.http.Header.VALIDATION_ERROR_SOURCE;
import static com.predic8.membrane.core.http.MimeType.TEXT_XML_UTF8;
import static com.predic8.membrane.core.interceptor.Outcome.ABORT;
import static java.nio.charset.StandardCharsets.UTF_8;
import static javax.xml.stream.XMLInputFactory.IS_REPLACING_ENTITY_REFERENCES;
import static javax.xml.stream.XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES;
import static org.apache.commons.lang3.exception.ExceptionUtils.throwableOfType;

public class SchematronValidator extends AbstractMessageValidator {
	private static final Logger log = LoggerFactory.getLogger(SchematronValidator.class.getName());

	private static final String SCHEMATRON_1_5_NAMESPACE = "http://www.ascc.net/xml/schematron";

	private final ValidatorPool<Transformer> transformers;
	private final XMLInputFactory xmlInputFactory;
	private final ValidatorInterceptor.FailureHandler failureHandler;
	private final ErrorDetailsPolicy errorDetailsPolicy;
	private final XOPReconstitutor xopr = new XOPReconstitutor();

	private final AtomicLong valid = new AtomicLong();
	private final AtomicLong invalid = new AtomicLong();

	@Override
	public String getName() {
		return "Schematron Validator";
	}

	public SchematronValidator(String schematron, ValidatorInterceptor.FailureHandler failureHandler, ResolverMap resolverMap, BeanFactory beanFactory, ErrorDetailsPolicy errorDetailsPolicy) throws Exception {
		this.failureHandler = failureHandler;
		this.errorDetailsPolicy = errorDetailsPolicy;

		final var fac = getTransformerFactory(beanFactory);
		final var schema = readSchema(fac, resolverMap, schematron);
		fac.setURIResolver((href, base) -> new StreamSource(SchematronValidator.class.getResourceAsStream(href)));
		Transformer t = fac.newTransformer(new StreamSource(SchematronValidator.class.getResourceAsStream("conformance1-5.xsl")));

		// transform schematron-XML into XSLT
		DOMResult r = new DOMResult();
		t.transform(new DOMSource(schema), r);

		// compile the XSLT once; Templates is thread-safe, the Transformers created from it are not
		fac.setURIResolver(null);
		Templates templates = fac.newTemplates(new DOMSource(r.getNode()));
		transformers = new ValidatorPool<>(() -> newTransformer(templates), Runtime.getRuntime().availableProcessors() * 2);

		xmlInputFactory = XMLInputFactory.newInstance();
		xmlInputFactory.setProperty(IS_REPLACING_ENTITY_REFERENCES, false);
		xmlInputFactory.setProperty(IS_SUPPORTING_EXTERNAL_ENTITIES, false);
	}

	/**
	 * The stylesheets do not match elements of another Schematron version. Without the check, compiling their output
	 * fails with an error that does not name the cause. They accept a schema without a namespace.
	 */
	private static Document readSchema(TransformerFactory factory, ResolverMap resolverMap, String location) throws Exception {
		final var result = new DOMResult();
		factory.newTransformer().transform(new StreamSource(resolverMap.resolve(location)), result);
		final var schema = (Document) result.getNode();
		final var namespace = schema.getDocumentElement().getNamespaceURI();
		if (namespace != null && !namespace.equals(SCHEMATRON_1_5_NAMESPACE))
			throw new ConfigurationException("The Schematron schema %s uses the namespace %s, which is not supported. Supported is Schematron 1.5 with the namespace %s."
					.formatted(location, namespace, SCHEMATRON_1_5_NAMESPACE));
		return schema;
	}

	/**
	 * @param beanFactory may define a bean called transformerFactory to replace the one of the JDK.
	 *                    Null without Spring, e.g. with a YAML configuration.
	 */
	private static TransformerFactory getTransformerFactory(BeanFactory beanFactory) {
		if (beanFactory == null || !beanFactory.containsBean("transformerFactory"))
			return TransformerFactory.newDefaultInstance();
		return beanFactory.getBean("transformerFactory", TransformerFactory.class);
	}

	private static Transformer newTransformer(Templates templates) {
		try {
			Transformer transformer = templates.newTransformer();
			transformer.setErrorListener(new NullErrorListener()); // silence console logging
			return transformer;
		} catch (TransformerConfigurationException e) {
			throw new IllegalStateException("Cannot create Schematron transformer", e);
		}
	}

	@Override
	public Outcome validateMessage(Exchange exc, Interceptor.Flow flow) {
		Message msg = exc.getMessage(flow);
		ByteArrayOutputStream baos = new ByteArrayOutputStream();

		try {
			Transformer transformer = transformers.borrow();
			try {
				transformer.transform(HardenedSaxParser.newSAXSource(new InputSource(xopr.reconstituteIfNecessary(msg))), new StreamResult(baos));
			} finally {
				transformers.release(transformer);
			}

			byte[] result = baos.toByteArray();

			// check for errors
			XMLEventReader parser;
			synchronized (xmlInputFactory) {
				parser = xmlInputFactory.createXMLEventReader(new ByteArrayInputStream(result));
			}
			while (parser.hasNext()) {
				XMLEvent event = parser.nextEvent();
				if (event.isStartElement()) {
					StartElement startElement = (StartElement)event;
					if (startElement.getName().getLocalPart().equals("failed-assert")) {
						setErrorMessage(exc, new String(result, UTF_8), false,getSourceOfError(msg) );
						invalid.incrementAndGet();
						return ABORT;
					}
				}
			}

		} catch (TransformerException e) {
			// The transformer wraps a failure to read the body while it is parsed
			final var bodyFailure = throwableOfType(e, MessageException.class);
			if (bodyFailure != null)
				throw bodyFailure;
			setErrorMessage(exc, e.getMessage(), true, getSourceOfError(msg));
			invalid.incrementAndGet();
			return ABORT;
		} catch (MessageException e) {
			// Not a validation verdict, answered by the ValidatorInterceptor
			throw e;
		} catch (Exception e) {
			log.error("", e);
			setErrorMessage(exc, "internal error", true, getSourceOfError(msg));
			invalid.incrementAndGet();
			return ABORT;
		}
		valid.incrementAndGet();
		return Outcome.CONTINUE;
	}

	private void setErrorMessage(Exchange exc, String message, boolean escape, String source) {
		String MSG_HEADER = "<?xml version=\"1.0\"?>\r\n<error" + (escape ? " source=\"" + StringEscapeUtils.escapeXml11(source) + "\"" : "") + ">";
		String MSG_FOOTER = "</error>";
		if (escape)
			message = MSG_HEADER + StringEscapeUtils.escapeXml11(message) + MSG_FOOTER;

		if (failureHandler != null) {
			failureHandler.handleFailure(message, exc);
		}
		String body = errorDetailsPolicy.validationDetails() ? message : MSG_HEADER + MSG_FOOTER;
		exc.setResponse(Response.badRequest().contentType(TEXT_XML_UTF8).body(body.getBytes(UTF_8)).build());
		if (!escape)
			exc.getResponse().getHeader().add(VALIDATION_ERROR_SOURCE, source);
	}

	@Override
	public long getValid() {
		return valid.get();
	}

	@Override
	public long getInvalid() {
		return invalid.get();
	}

	private static final class NullErrorListener implements ErrorListener {
		@Override
		public void warning(TransformerException exception) {
		}

		@Override
		public void fatalError(TransformerException exception) {
		}

		@Override
		public void error(TransformerException exception) {
		}
	}
}