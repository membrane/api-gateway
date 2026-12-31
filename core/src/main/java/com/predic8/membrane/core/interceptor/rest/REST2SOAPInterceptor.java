/* Copyright 2011, 2012 predic8 GmbH, www.predic8.com

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

   http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License. */
package com.predic8.membrane.core.interceptor.rest;

import com.predic8.membrane.core.http.ReadingBodyException;
import java.io.IOException;
import com.predic8.membrane.annot.MCAttribute;
import com.predic8.membrane.annot.MCChildElement;
import com.predic8.membrane.annot.MCElement;
import com.predic8.membrane.annot.Required;
import com.predic8.membrane.core.config.AbstractXmlElement;
import com.predic8.membrane.core.exchange.AbstractExchange;
import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.http.Header;
import com.predic8.membrane.core.http.Response;
import com.predic8.membrane.core.interceptor.Outcome;
import com.predic8.membrane.core.proxies.AbstractServiceProxy;
import com.predic8.membrane.core.proxies.SSLableProxy;
import com.predic8.membrane.core.util.xml.parser.HardenedStaxInputFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;

import javax.xml.stream.XMLEventReader;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import javax.xml.stream.XMLStreamWriter;
import javax.xml.stream.events.XMLEvent;
import javax.xml.transform.stream.StreamSource;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import static com.predic8.membrane.annot.Constants.SOAP12_NS;
import static com.predic8.membrane.core.exceptions.ProblemDetails.user;
import static com.predic8.membrane.core.http.Header.ACCEPT;
import static com.predic8.membrane.core.http.Header.CONTENT_TYPE;
import static com.predic8.membrane.core.http.MimeType.*;
import static com.predic8.membrane.core.interceptor.Outcome.ABORT;
import static com.predic8.membrane.core.interceptor.Outcome.CONTINUE;
import static java.nio.charset.StandardCharsets.UTF_8;


/**
 * @description <p>Converts REST requests into SOAP messages.</p>
 * <h3>Security Hint</h3>
 * <p>The mapping expressions run on the request path. Overlapping quantifiers such as <code>(.*)/(.*)</code>
 * can take a long time on crafted paths. See
 * <a href="https://www.membrane-api.io/security/membrane-redos-protection.html">ReDoS Protection</a>.</p>
 * @topic 6. Web Services with SOAP and WSDL
 */
@MCElement(name = "rest2Soap")
public class REST2SOAPInterceptor extends SOAPRESTHelper {

    private static final Logger log = LoggerFactory.getLogger(REST2SOAPInterceptor.class.getName());
    private List<Mapping> mappings = new ArrayList<>();

    public REST2SOAPInterceptor() {
        name = "rest 2 soap gateway";
    }

    @Override
    public Outcome handleRequest(Exchange exc) {
        String uri = getURI(exc);
        log.debug("uri: {}", uri);

        Mapping mapping = findFirstMatchingRegEx(uri);
        if (mapping == null)
            return CONTINUE;

        // A parser takes a body that breaks off for a premature end of the document, or does not notice
        exc.getRequest().getBody().read();

        try {
            transformAndReplaceBody(exc.getRequest(), mapping.requestXSLT,
                    getRequestXMLSource(exc), exc.getStringProperties());
        } catch (Exception e) {
            rethrowMessageFailure(e);
            log.error("", e);
            user(router.getConfiguration().isProduction(), getDisplayName())
                    .detail("Could not covert REST to SOAP!")
                    .exception(e)
                    .buildAndSetResponse(exc);
            return ABORT;
        }

        modifyRequest(exc, mapping);

        return CONTINUE;
    }

    @Override
    public Outcome handleResponse(Exchange exc) {
        try {
            return handleResponseInternal(exc);
        } catch (Exception e) {
            rethrowMessageFailure(e);
            log.error("", e);
            user(router.getConfiguration().isProduction(), getDisplayName())
                    .detail("Could not covert SOAP to REST!")
                    .exception(e)
                    .buildAndSetResponse(exc);
            return ABORT;
        }
    }

    public Outcome handleResponseInternal(Exchange exc) throws Exception {
        Mapping mapping = getRESTURL(exc);
        log.debug("restURL: {}", mapping);
        if (mapping == null || mapping.getResponseXSLT().isEmpty())
            return CONTINUE;

        // A parser takes a body that breaks off for a premature end of the document, or does not notice
        exc.getResponse().getBody().read();

        if (log.isDebugEnabled()) {
            try (final var body = exc.getResponse().getBodyAsStreamDecoded()) {
                log.debug("response: {}", new String(getTransformer(null).transform(new StreamSource(body), exc.getStringProperties()), UTF_8));
            }
        }

        try (final var body = exc.getResponse().getBodyAsStreamDecoded()) {
            exc.getResponse().setBodyContent(getTransformer(mapping.responseXSLT).transform(new StreamSource(body)));
        }
        Header header = exc.getResponse().getHeader();
        header.removeFields(CONTENT_TYPE);
        header.setContentType(TEXT_XML_UTF8);

        XML2HTTP.unwrapMessageIfNecessary(exc.getResponse());
        convertResponseToJSONIfNecessary(exc.getRequest().getHeader(), exc.getResponse(), exc.getStringProperties());

        return CONTINUE;
    }

    private void convertResponseToJSONIfNecessary(Header header, Response response, Map<String, String> properties) throws Exception {
        if (!response.isXML())
            return;

        String accept = header.getFirstValue(ACCEPT);
        if (accept == null)
            return;

        List<MediaType> types = sortMimeTypeByQualityFactorDescending(accept);
        if (types.isEmpty())
            return;

        if (!isJson(types.getFirst().toString()))
            return;

        try (final var body = response.getBodyAsStreamDecoded()) {
            response.setBodyContent(xml2json(body, properties));
        }
        setJSONContentType(response.getHeader());
    }

    private byte[] xml2json(InputStream xmlResp, Map<String, String> properties) throws Exception {
        return getTransformer("classpath:/com/predic8/membrane/core/interceptor/rest/xml2json.xsl").
                transform(new StreamSource(xmlResp), properties);
    }



    private Mapping getRESTURL(Exchange exc) {
        return exc.getProperty("mapping", Mapping.class);
    }

    private Mapping findFirstMatchingRegEx(String uri) {
        for (Mapping m : mappings) {
            if (Pattern.matches(m.regex, uri))
                return m;
        }
        return null;
    }

    private void modifyRequest(AbstractExchange exc, Mapping mapping) {

        exc.getRequest().setMethod("POST");
        exc.getRequest().getHeader().setSOAPAction(mapping.soapAction);
        Header header = exc.getRequest().getHeader();
        header.removeFields(CONTENT_TYPE);
        header.setContentType(isSOAP12(exc) ? APPLICATION_SOAP_XML : TEXT_XML_UTF8);

        exc.setProperty("mapping", mapping);
        setServiceEndpoint(exc, mapping);
    }

    private boolean isSOAP12(AbstractExchange exc) {
        // Determine SOAP version per-request; do not cache in instance state
        try (final var body = exc.getRequest().getBodyAsStreamDecoded()) {
            return SOAP12_NS.equals(getRootElementNamespace(body));
        } catch (IOException e) {
            throw new ReadingBodyException(e);
        }
    }

    private String getRootElementNamespace(InputStream stream) {
        try {
            XMLEventReader xer = HardenedStaxInputFactory.inputFactory().createXMLEventReader(stream);
            while (xer.hasNext()) {
                XMLEvent event = xer.nextEvent();
                if (event.isStartElement())
                    return event.asStartElement().getName().getNamespaceURI();
            }
        } catch (XMLStreamException e) {
            log.error("Could not determine root element namespace for check whether namespace is SOAP 1.2.", e);
        }
        return null;
    }

    private void setJSONContentType(Header header) {
        header.removeFields(CONTENT_TYPE);
        header.setContentType(APPLICATION_JSON_UTF8);
    }

    private void setServiceEndpoint(AbstractExchange exc, Mapping mapping) {
        exc.getRequest().setUri(
                getURI(exc).replaceAll(mapping.regex, mapping.soapURI));

        String newDestination = getNewDestination(exc);
        exc.getDestinations().clear();
        exc.getDestinations().add(newDestination);

        log.debug("destination set to: {}", newDestination);
    }

    private String getNewDestination(AbstractExchange exc) {
        return getProtocol(exc) + "://" + ((AbstractServiceProxy) exc.getProxy()).getTargetHost() + ":"
               + ((AbstractServiceProxy) exc.getProxy()).getTargetPort()
               + exc.getRequest().getUri();
    }

    private String getProtocol(AbstractExchange exc) {
        if (exc.getProxy() instanceof SSLableProxy sp) {
            if (sp.getSslOutboundContext() != null) {
                return "https";
            }
        }
        return "http";
    }

    private String getURI(AbstractExchange exc) {
        return exc.getRequest().getUri();
    }

    public List<Mapping> getMappings() {
        return mappings;
    }

    /**
     * @description Specifies the mappings. The first matching mapping will be applied to the request.
     */
    @MCChildElement
    public void setMappings(List<Mapping> mappings) {
        this.mappings = mappings;
    }

    @Override
    public String getShortDescription() {
        return "Transforms REST requests into SOAP and responses vice versa.";
    }

    @MCElement(name = "mapping", component = false, id = "rest2Soap-mapping")
    public static class Mapping extends AbstractXmlElement {
        public String regex;
        public String soapAction;
        public String soapURI;
        public String requestXSLT;
        public String responseXSLT;

        @Override
        protected void parseAttributes(XMLStreamReader token) {
            regex = token.getAttributeValue("", "regex");
            soapAction = token.getAttributeValue("", "soapAction");
            soapURI = token.getAttributeValue("", "soapURI");
            requestXSLT = token.getAttributeValue("", "requestXSLT");
            responseXSLT = token.getAttributeValue("", "responseXSLT");
        }

        @Override
        public void write(XMLStreamWriter out) throws XMLStreamException {
            out.writeStartElement("mapping");

            out.writeAttribute("regex", regex);
            out.writeAttribute("soapAction", soapAction);
            out.writeAttribute("soapURI", soapURI);
            out.writeAttribute("requestXSLT", requestXSLT);
            out.writeAttribute("responseXSLT", responseXSLT);
            out.writeEndElement();
        }

        public String getRegex() {
            return regex;
        }

        /**
         * @description Java Regular expression
         * @example /bank/.*
         */
        @Required
        @MCAttribute
        public void setRegex(String regex) {
            this.regex = regex;
        }

        public String getSoapAction() {
            return soapAction;
        }

        /**
         * @description Value of the soapAction header field.
         */
        @Required
        @MCAttribute
        public void setSoapAction(String soapAction) {
            this.soapAction = soapAction;
        }

        @SuppressWarnings("unused")
        public String getSoapURI() {
            return soapURI;
        }

        /**
         * @description Endpoint address of the SOAP service.
         * @example /axis2/$1
         */
        @Required
        @MCAttribute
        public void setSoapURI(String soapURI) {
            this.soapURI = soapURI;
        }

        public String getRequestXSLT() {
            return requestXSLT;
        }

        /**
         * @description Transformation that will be applied to the request.
         * @example blz-request.xsl
         */
        @Required
        @MCAttribute
        public void setRequestXSLT(String requestXSLT) {
            this.requestXSLT = requestXSLT;
        }

        public String getResponseXSLT() {
            return responseXSLT;
        }

        /**
         * @description Transformation that will be applied to the response.
         * @example shop-request.xsl
         */
        @Required
        @MCAttribute
        public void setResponseXSLT(String responseXSLT) {
            this.responseXSLT = responseXSLT;
        }
    }
}
