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

import com.predic8.membrane.annot.Constants.SoapVersion;
import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.http.Message;
import com.predic8.membrane.core.interceptor.Interceptor;
import com.predic8.membrane.core.interceptor.Outcome;
import com.predic8.membrane.core.multipart.XOPReconstitutor;
import com.predic8.membrane.core.resolver.ResolverMap;
import com.predic8.membrane.core.resolver.ResourceRetrievalException;
import com.predic8.membrane.core.util.ConfigurationException;
import com.predic8.membrane.core.util.LSInputImpl;
import com.predic8.membrane.core.util.wsdl.parser.Definitions.SOAPVersion;
import com.predic8.membrane.core.util.xml.XMLUtil;
import com.predic8.membrane.core.util.xml.parser.HardenedSchemaFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.w3c.dom.Element;
import org.w3c.dom.ls.LSResourceResolver;
import org.xml.sax.SAXException;

import javax.xml.XMLConstants;
import javax.xml.namespace.QName;
import javax.xml.transform.Source;
import javax.xml.transform.stream.StreamSource;
import javax.xml.validation.Schema;
import javax.xml.validation.Validator;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.*;
import java.util.function.Supplier;

import static com.predic8.membrane.annot.Constants.SoapVersion.SOAP11;
import static com.predic8.membrane.annot.Constants.SoapVersion.SOAP12;
import static com.predic8.membrane.annot.Constants.XSD_NS;
import static com.predic8.membrane.core.interceptor.Outcome.CONTINUE;
import static com.predic8.membrane.core.interceptor.schemavalidation.WSDLMessageElementExtractor.*;
import static com.predic8.membrane.core.util.SOAPUtil.FaultCode.Client;
import static com.predic8.membrane.core.util.SOAPUtil.FaultCode.Server;
import static com.predic8.membrane.core.util.SOAPUtil.*;
import static com.predic8.membrane.core.util.wsdl.parser.Definitions.SOAPVersion.SOAP_11;
import static com.predic8.membrane.core.util.wsdl.parser.Definitions.SOAPVersion.SOAP_12;
import static java.nio.charset.StandardCharsets.UTF_8;

public class WSDLValidator extends AbstractXMLSchemaValidator {

    private static final Logger log = LoggerFactory.getLogger(WSDLValidator.class.getName());

    /**
     * Exchange property key {@link #validateMessage} caches the current {@link SOAPAnalysisResult}
     * under, so {@link #soapVersionOf} can report the rejected message's SOAP version without
     * parsing it again.
     */
    private static final String SOAP_ANALYSIS_PROPERTY = "wsdlValidator.soapAnalysis";

    /**
     * List of toplevel soapElements that are valid for requests, {@link WSDLMessageElementExtractor#EMPTY_BODY}
     * if the Body may be empty
     */
    private final Set<QName> requestElements;

    /**
     * List of toplevel soapElements that are valid for responses, {@link WSDLMessageElementExtractor#EMPTY_BODY}
     * if the Body may be empty
     */
    private final Set<QName> responseElements;

    /**
     * Which header blocks are validated.
     */
    public enum HeaderValidation {
        /**
         * No header blocks.
         */
        NONE,
        /**
         * Only header blocks bound via soap:header in the binding: on the input of any of its
         * operations for requests, on the output for responses, and via soap:headerfault for
         * faults. A bound element that none of the WSDL's schemas declares is skipped with a
         * warning.
         */
        BOUND,
        /**
         * In addition, every header block that one of the WSDL's schemas declares as a global
         * element, whether bound or not.
         */
        DECLARED
    }

    /**
     * Header blocks validated in requests resp. responses, see {@link HeaderValidation}. Other
     * header blocks, e.g. WS-Security or WS-Addressing ones added by infrastructure, are not
     * described by the WSDL and are let through.
     */
    private final Set<QName> requestHeaderElements;

    private final Set<QName> responseHeaderElements;

    /**
     * Header blocks validated in faults, see {@link HeaderValidation}. A wsdl:fault cannot bind
     * header blocks, but a soap:headerfault binds those of a fault about a header block.
     */
    private final Set<QName> faultHeaderElements;

    /**
     * Header blocks a request resp. response must carry, by its body element. Empty unless bound
     * header blocks are required.
     */
    private final Map<QName, Set<QName>> requiredRequestHeaderElements;

    private final Map<QName, Set<QName>> requiredResponseHeaderElements;

    private final Set<SOAPVersion> versions;

    private final boolean skipFaults;

    /**
     * Elements allowed as the payload of a SOAP fault's detail/Detail, as declared via
     * wsdl:fault on the service's operations.
     */
    private final Set<QName> faultDetailElements;

    /**
     * Schemas describing the structural shape of a SOAP 1.1/1.2 Fault element (faultcode/
     * faultstring/detail resp. Code/Reason/Detail). Membrane doesn't otherwise bundle a SOAP
     * envelope schema, so these are compiled once per validator instance from small dedicated
     * resources rather than being derived from the WSDL. A fault must match one of the shapes of
     * its SOAP version; SOAP 1.1 has two, see soap11-fault.xsd.
     */
    private final Map<SoapVersion, List<Schema>> faultStructureSchemas;

    /**
     * One pool of ready-to-use validators per fault shape of each SOAP version, filled in
     * {@link #init()}. Kept apart from the pool of the WSDL's embedded schemas: that one is
     * iterated looking for <i>any</i> schema the message matches, whereas only the fault shapes of
     * the message's SOAP version apply.
     */
    private Map<SoapVersion, List<ValidatorPool<Validator>>> faultStructureValidators;

    /**
     * Parsed WSDL document
     */
    private final com.predic8.membrane.core.util.wsdl.parser.Definitions definitions;

    public WSDLValidator(ResolverMap resourceResolver, String location, String serviceName, ValidatorInterceptor.FailureHandler failureHandler, boolean skipFaults) {
        this(resourceResolver, location, serviceName, failureHandler, skipFaults, ErrorDetailsPolicy.FULL);
    }

    public WSDLValidator(ResolverMap resourceResolver, String location, String serviceName, ValidatorInterceptor.FailureHandler failureHandler, boolean skipFaults, ErrorDetailsPolicy errorDetailsPolicy) {
        this(resourceResolver, location, serviceName, failureHandler, skipFaults, errorDetailsPolicy, HeaderValidation.NONE);
    }

    public WSDLValidator(ResolverMap resourceResolver, String location, String serviceName, ValidatorInterceptor.FailureHandler failureHandler, boolean skipFaults, ErrorDetailsPolicy errorDetailsPolicy, HeaderValidation headerValidation) {
        this(resourceResolver, location, serviceName, failureHandler, skipFaults, errorDetailsPolicy, headerValidation, false);
    }

    /**
     * @param requireBoundHeaders whether a request resp. response must carry the header blocks bound
     *                            via soap:header on the input resp. output of its operation
     */
    public WSDLValidator(ResolverMap resourceResolver, String location, String serviceName, ValidatorInterceptor.FailureHandler failureHandler, boolean skipFaults, ErrorDetailsPolicy errorDetailsPolicy, HeaderValidation headerValidation, boolean requireBoundHeaders) {
        super(resourceResolver, location, failureHandler, errorDetailsPolicy);
        this.skipFaults = skipFaults;

        try {
            definitions = com.predic8.membrane.core.util.wsdl.parser.Definitions.parse(resourceResolver, location);
        } catch (ResourceRetrievalException e) {
            throw new ConfigurationException("""
                    Could not extract embedded schemas from WSDL at location %s.
                    """.formatted(location), e);
        } catch (Exception e) {
            throw new ConfigurationException("""
                    Could not parse WSDL as XML document at location %s.
                    Error Message: %s
                    """.formatted(location, e.getMessage()), e);
        }

        requestElements = getPossibleRequestElements(definitions, serviceName);
        responseElements = getPossibleResponseElements(definitions, serviceName);
        requestHeaderElements = getHeaderElements(() -> getPossibleRequestHeaderElements(definitions, serviceName), headerValidation);
        responseHeaderElements = getHeaderElements(() -> getPossibleResponseHeaderElements(definitions, serviceName), headerValidation);
        faultHeaderElements = getHeaderElements(() -> getPossibleFaultHeaderElements(definitions, serviceName), headerValidation);
        requiredRequestHeaderElements = requireBoundHeaders ? getRequiredRequestHeaderElements(definitions, serviceName) : Map.of();
        requiredResponseHeaderElements = requireBoundHeaders ? getRequiredResponseHeaderElements(definitions, serviceName) : Map.of();
        faultDetailElements = getPossibleFaultDetailElements(definitions, serviceName);
        versions = definitions.getSoapVersions();

        faultStructureSchemas = new EnumMap<>(SoapVersion.class);
        // The WS-I shape comes first, as its errors are the ones reported for an invalid fault.
        faultStructureSchemas.put(SOAP11, List.of(
                compileFaultStructureSchema("soap11-fault-wsi.xsd"),
                compileFaultStructureSchema("soap11-fault.xsd")));
        faultStructureSchemas.put(SOAP12, List.of(compileFaultStructureSchema("soap12-fault.xsd")));
    }

    /**
     * The bound header blocks are only looked up if headers are validated, as the lookup warns
     * about those it cannot validate.
     */
    private Set<QName> getHeaderElements(Supplier<Set<QName>> bound, HeaderValidation headerValidation) {
        return switch (headerValidation) {
            case NONE -> Set.of();
            case BOUND -> bound.get();
            case DECLARED -> {
                final var result = new HashSet<>(bound.get());
                result.addAll(getGlobalElements(definitions));
                yield result;
            }
        };
    }

    @Override
    public void init() {
        super.init();
        faultStructureValidators = new EnumMap<>(SoapVersion.class);
        faultStructureSchemas.forEach((version, schemas) ->
                faultStructureValidators.put(version, schemas.stream()
                        .map(schema -> new ValidatorPool<>(() -> newHardenedValidator(schema), poolConcurrency()))
                        .toList()));
    }

    private static Validator newHardenedValidator(Schema schema) {
        var validator = schema.newValidator();
        HardenedSchemaFactory.hardenValidator(validator);
        validator.setErrorHandler(new SchemaValidatorErrorHandler());
        return validator;
    }

    private static Schema compileFaultStructureSchema(String resourceName) {
        try {
            var sf = HardenedSchemaFactory.newInstance(XSD_NS);
            // Both fault schemas import the XML namespace for xml:lang; serve it from the bundled
            // xml.xsd instead of letting the (hardened, network-blocked) factory fetch it.
            sf.setResourceResolver((type, namespaceURI, publicId, systemId, baseURI) -> {
                if (!XMLConstants.XML_NS_URI.equals(namespaceURI)) {
                    return null;
                }
                try {
                    return new LSInputImpl(publicId, systemId,
                            Objects.requireNonNull(WSDLValidator.class.getResourceAsStream("xml.xsd"),
                                    "Bundled schema resource not found: xml.xsd"));
                } catch (IOException e) {
                    throw new RuntimeException("Cannot load bundled xml.xsd.", e);
                }
            });
            return sf.newSchema(new StreamSource(
                    Objects.requireNonNull(WSDLValidator.class.getResourceAsStream(resourceName),
                            "Bundled schema resource not found: " + resourceName)));
        } catch (SAXException e) {
            throw new ConfigurationException("Cannot load bundled SOAP fault schema %s.".formatted(resourceName), e);
        }
    }

    @Override
    public String getName() {
        return "wsdl-validator";
    }

    @Override
    public Outcome validateMessage(Exchange exc, Interceptor.Flow flow) throws Exception {
        var message = exc.getMessage(flow);

        if (flow == Interceptor.Flow.RESPONSE && message.isBodyEmpty() ) {
            log.info("Skipping validation of empty response.");
            return CONTINUE;
        }

        // The whole message is read once up front, so that its envelope is checked before any of
        // its content is validated, whether the Body is empty or not.
        final var envelope = validateSOAPEnvelope(xopr, message);
        var result = envelope.analysis();
        // Cached so a rejection can report the message's SOAP version (see #soapVersionOf)
        // without parsing the message a second time.
        exc.setProperty(SOAP_ANALYSIS_PROPERTY, result);

        if (!result.isSOAP()) {
            return abort(exc, flow, "Not a valid SOAP message.");
        }

        // wsdl:fault describes what a service returns, so a fault is never a legal request - not
        // even with skipFaults, which is about tolerating the faults a backend sends back.
        if (result.isFault() && flow == Interceptor.Flow.REQUEST) {
            return abort(exc, flow, "A SOAP Fault is not a valid request. Possible elements are %s".formatted(requestElements));
        }

        if (result.isFault() && skipFaults) {
            log.debug("Skipping validation of fault message.");
            return CONTINUE;
        }

        if (!versions.isEmpty()) {
            if (result.version() == SOAP11 && !versions.contains(SOAP_11)) {
                return abort(exc, flow, "SOAP version 1.1 is not valid");
            }
            if (result.version() == SOAP12 && !versions.contains(SOAP_12)) {
                return abort(exc, flow, "SOAP version 1.2 is not valid");
            }
        }

        if (!envelope.errors().isEmpty()) {
            return abort(exc, flow, envelope.errors());
        }

        if (result.isFault()) {
            return validateFault(exc, message, result.version());
        }

        final var bodyElement = result.soapElement() == null ? EMPTY_BODY : result.soapElement();
        if (flow == Interceptor.Flow.REQUEST && !isPossibleRequestElement(bodyElement)) {
            return abort(exc, flow, getInvalidBodyElementMessage(bodyElement, "request", requestElements));
        }
        if (flow == Interceptor.Flow.RESPONSE && !isPossibleResponseElement(bodyElement)) {
            return abort(exc, flow, getInvalidBodyElementMessage(bodyElement, "response", responseElements));
        }

        var exceptions = new ArrayList<Exception>();
        var required = (flow == Interceptor.Flow.REQUEST ? requiredRequestHeaderElements : requiredResponseHeaderElements)
                .getOrDefault(bodyElement, Set.of());
        if (!validateHeaders(message, flow == Interceptor.Flow.REQUEST ? requestHeaderElements : responseHeaderElements, required, exceptions)) {
            return abort(exc, flow, exceptions);
        }
        // An empty Body has no content to validate against the schemas.
        if (bodyElement.equals(EMPTY_BODY)) {
            valid.incrementAndGet();
            return CONTINUE;
        }
        return super.validateMessage(exc, flow);
    }

    private static String getInvalidBodyElementMessage(QName bodyElement, String messageKind, Set<QName> possible) {
        final var possibleElements = possible.stream()
                .map(element -> element.equals(EMPTY_BODY) ? "an empty Body" : element.toString())
                .toList();
        if (bodyElement.equals(EMPTY_BODY))
            return "An empty SOAP Body is not a valid %s. Possible elements are %s".formatted(messageKind, possibleElements);
        return "%s is not a valid %s element. Possible elements are %s".formatted(bodyElement, messageKind, possibleElements);
    }

    /**
     * Validates each header block selected by {@link HeaderValidation} against the WSDL's embedded
     * schemas, one block at a time, and checks that the required header blocks are present. The
     * message is parsed once; each block is recorded and replayed for every schema it is tried
     * against.
     *
     * @param required   header blocks the message must carry
     * @param exceptions collects the errors of the first block that did not validate, or one per
     *                   missing required block
     * @return {@code true} if all selected header blocks validated and all required ones are present
     */
    private boolean validateHeaders(Message message, Set<QName> validated, Set<QName> required, List<Exception> exceptions) throws IOException {
        if (validated.isEmpty() && required.isEmpty())
            return true;
        final var present = new HashSet<QName>();
        try {
            if (!SOAPHeaderBlockRecorder.forEach(xopr.reconstituteIfNecessary(message), validated, present::add,
                    block -> validateHeaderBlock(block, exceptions)))
                return false;
        } catch (SAXException e) {
            exceptions.add(e);
            return false;
        }
        final var missing = required.stream().filter(name -> !present.contains(name)).toList();
        missing.forEach(name -> exceptions.add(new Exception("The SOAP header block %s required by the WSDL binding is missing.".formatted(name))));
        return missing.isEmpty();
    }

    /**
     * The block is validated without the SOAP attributes on its root first, as its schema usually
     * does not declare them. A schema may declare them, though, even as required, so a block that
     * does not validate without them is validated once more with them.
     * <p>
     * The errors reported are those of the second validation, unless it reports an attribute as
     * not allowed: then the schema does not declare the SOAP attributes, and the errors of the
     * first validation are the ones about the block's content.
     */
    private boolean validateHeaderBlock(RecordedElement block, List<Exception> exceptions) {
        final var errors = new ArrayList<Exception>();
        if (validateAgainstSchemas(block::toSource, errors))
            return true;
        if (!block.isStartChanged()) {
            exceptions.addAll(errors);
            return false;
        }
        final var originalErrors = new ArrayList<Exception>();
        if (validateAgainstSchemas(block::toOriginalSource, originalErrors))
            return true;
        exceptions.addAll(isAttributeNotAllowed(originalErrors) ? errors : originalErrors);
        return false;
    }

    /**
     * An attribute the schema does not allow is reported as cvc-complex-type.3.2.2. The message
     * starts with that key in every locale.
     */
    private static boolean isAttributeNotAllowed(List<Exception> errors) {
        return errors.stream()
                .map(Exception::getMessage)
                .anyMatch(message -> message != null && message.startsWith("cvc-complex-type.3.2.2"));
    }

    /**
     * Validates a SOAP fault: first structurally, against the bundled SOAP 1.1/1.2 Fault shape
     * (faultcode/faultstring/detail resp. Code/Reason/Detail), then its header blocks selected by
     * {@link HeaderValidation}, then - if a detail/Detail payload
     * is present and the WSDL declares wsdl:fault elements for this service - validates that
     * payload against the WSDL's embedded schemas, same as request/response elements.
     * <p>
     * Only reached in the response flow: a fault is rejected outright as a request, so every
     * rejection here is reported against {@link Interceptor.Flow#RESPONSE}.
     */
    private Outcome validateFault(Exchange exc, Message message, SoapVersion version) throws Exception {
        var exceptions = new ArrayList<Exception>();

        // Only SOAP 1.1 and 1.2 fault shapes are bundled. analyseSOAPMessage cannot currently
        // report any other version for a message it accepted as SOAP, so this is a guard against
        // an invariant three classes away - not a reachable state.
        var structureValidators = faultStructureValidators.get(version);
        if (structureValidators == null) {
            return abort(exc, Interceptor.Flow.RESPONSE, "Cannot validate a fault of SOAP version %s. Only SOAP 1.1 and SOAP 1.2 faults are supported.".formatted(version));
        }

        if (!validateFaultStructure(structureValidators, message, exceptions)) {
            return abort(exc, Interceptor.Flow.RESPONSE, exceptions);
        }

        if (!validateHeaders(message, faultHeaderElements, Set.of(), exceptions)) {
            return abort(exc, Interceptor.Flow.RESPONSE, exceptions);
        }

        var detailEntries = extractFaultDetailElements(xopr, message, version);
        if (detailEntries.isEmpty()) {
            // detail/Detail is optional per the SOAP spec, and may be empty.
            return CONTINUE;
        }
        if (faultDetailElements.isEmpty()) {
            log.debug("WSDL declares no wsdl:fault for this service; skipping validation of fault detail content.");
            return CONTINUE;
        }
        // SOAP allows several detail entries, but a WSDL fault message has a single part, so a
        // WSDL-described fault carries exactly one - and only that one could be validated below.
        if (detailEntries.size() > 1) {
            return abort(exc, Interceptor.Flow.RESPONSE, "A fault detail must contain exactly one element, because a WSDL fault message has a single part, but found %d: %s".formatted(detailEntries.size(), detailEntries));
        }
        var detailElement = detailEntries.getFirst();
        if (!faultDetailElements.contains(detailElement)) {
            return abort(exc, Interceptor.Flow.RESPONSE, "%s is not a valid fault detail element. Possible elements are %s".formatted(detailElement, faultDetailElements));
        }

        if (!validateAgainstSchemas(() -> getFaultDetailBody(xopr.reconstituteIfNecessary(message), version), exceptions)) {
            return abort(exc, Interceptor.Flow.RESPONSE, exceptions);
        }
        valid.incrementAndGet();
        return CONTINUE;
    }

    /**
     * @param exceptions collects the validation errors of the first fault shape if the fault
     *                   matches none of them
     * @return {@code true} if the fault matches one of the fault shapes
     */
    private boolean validateFaultStructure(List<ValidatorPool<Validator>> structureValidators, Message message, List<Exception> exceptions) {
        List<Exception> firstErrors = null;
        for (final var pool : structureValidators) {
            final var errors = new ArrayList<Exception>();
            if (validateWith(pool, getMessageBody(xopr.reconstituteIfNecessary(message)), errors)) {
                return true;
            }
            if (firstErrors == null) {
                firstErrors = errors;
            }
        }
        if (firstErrors != null) {
            exceptions.addAll(firstErrors);
        }
        return false;
    }

    private boolean isPossibleRequestElement(javax.xml.namespace.QName name) {
        return isPossibleSOAPElement(requestElements, name);
    }

    private boolean isPossibleResponseElement(javax.xml.namespace.QName name) {
        return isPossibleSOAPElement(responseElements, name);
    }

    private boolean isPossibleSOAPElement(Set<QName> elementNames, QName name) {
        return elementNames.contains(name);
    }

    @Override
    protected List<Element> getSchemas() {
        return definitions.getSchemaElements();
    }

    /**
     * Each schema embedded in the WSDL is compiled into its own validator. A schema that
     * references a type from another embedded schema via a namespace-only {@code <xsd:import>}
     * (no {@code schemaLocation}) would otherwise fail to resolve, because the default
     * location-based resolver has no systemId to work with. This resolver serves such imports
     * from the WSDL's own embedded schemas, delegating everything else to the default resolver.
     */
    @Override
    protected LSResourceResolver getResourceResolver() {
        LSResourceResolver delegate = super.getResourceResolver();
        return (type, namespaceURI, publicId, systemId, baseURI) -> {
            if (systemId == null && namespaceURI != null) {
                var embedded = definitions.getEmbeddedSchema(namespaceURI);
                if (embedded.isPresent()) {
                    try {
                        String xsd = XMLUtil.xmlNode2String(embedded.get().getSchemaElement());
                        return new LSInputImpl(publicId, location, new ByteArrayInputStream(xsd.getBytes(UTF_8)));
                    } catch (Exception e) {
                        throw new ConfigurationException(
                                "Could not resolve embedded schema for namespace %s in WSDL at %s."
                                        .formatted(namespaceURI, location), e);
                    }
                }
            }
            return delegate.resolveResource(type, namespaceURI, publicId, systemId, baseURI);
        };
    }

    @Override
    protected Source getMessageBody(InputStream input) {
        return getSOAPBody(input);
    }

    @Override
    protected void setErrorResponse(Exchange exchange, Interceptor.Flow flow, String message) {
        setFaultResponse(exchange, flow, Map.of("error", message));
    }

    @Override
    protected void setErrorResponse(Exchange exchange, Interceptor.Flow flow, List<Exception> exceptions) {
        setFaultResponse(exchange, flow, Map.of("validation", convertExceptionsToMap(exceptions)));
    }

    /**
     * Sends a SOAP fault reporting the rejection. The fault code and reason always identify the
     * rejection; the {@code detail} content is only filled in when the configuration allows the
     * validation details to be disclosed.
     * <p>
     * A rejected request is the client's fault: Client (SOAP 1.1) resp. Sender (SOAP 1.2). A
     * rejected response is the backend's, not the client's: Server resp. Receiver. The fault code
     * decides the status, see {@link com.predic8.membrane.core.util.SOAPUtil#createSOAPFaultResponse}.
     */
    private void setFaultResponse(Exchange exchange, Interceptor.Flow flow, Map<String, Object> detail) {
        exchange.setResponse(createSOAPFaultResponse(flow == Interceptor.Flow.REQUEST ? Client : Server, getErrorTitle(),
                errorDetailsPolicy.validationDetails() ? detail : Map.of(), soapVersionOf(exchange)));
    }

    /**
     * The SOAP version of the message being rejected, so the fault reporting the rejection is
     * itself a well-formed fault for that version. Falls back to SOAP 1.1 when the version can't
     * be determined - e.g. the message was rejected for not being SOAP at all.
     * <p>
     * Reads the {@link SOAPAnalysisResult} that {@link #validateMessage} cached on the exchange
     * rather than re-parsing the message: every rejection is reported via {@link #abort}, which
     * is only ever reached after {@code validateMessage} has analysed the message once already.
     */
    private SoapVersion soapVersionOf(Exchange exchange) {
        return exchange.getProperty(SOAP_ANALYSIS_PROPERTY, SOAPAnalysisResult.class).version() == SOAP12 ? SOAP12 : SOAP11;
    }

    @Override
    protected String getPreliminaryError(XOPReconstitutor xopr, Message msg) {
        if (isSOAP(xopr, msg))
            return null;
        return "Not a SOAP message.";
    }

    @Override
    public String getErrorTitle() {
        return "WSDL message validation failed";
    }
}