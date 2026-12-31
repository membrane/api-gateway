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

package com.predic8.membrane.core.interceptor.schemavalidation;

import com.predic8.membrane.annot.MCAttribute;
import com.predic8.membrane.annot.MCChildElement;
import com.predic8.membrane.annot.MCElement;
import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.http.MessageException;
import com.predic8.membrane.core.interceptor.AbstractInterceptor;
import com.predic8.membrane.core.interceptor.Outcome;
import com.predic8.membrane.core.interceptor.schemavalidation.WSDLValidator.HeaderValidation;
import com.predic8.membrane.core.interceptor.schemavalidation.json.JSONYAMLSchemaValidator;
import com.predic8.membrane.core.interceptor.schemavalidation.json.SchemaMappings;
import com.predic8.membrane.core.proxies.SOAPProxy;
import com.predic8.membrane.core.resolver.ResolverMap;
import com.predic8.membrane.core.util.ConfigurationException;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.BeansException;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationContextAware;

import java.util.HashMap;
import java.util.Map;

import static com.predic8.membrane.core.exceptions.BodyFailureProblems.bodyFailure;
import static com.predic8.membrane.core.exceptions.ProblemDetails.internal;
import static com.predic8.membrane.core.interceptor.Interceptor.Flow.REQUEST;
import static com.predic8.membrane.core.interceptor.Interceptor.Flow.RESPONSE;
import static com.predic8.membrane.core.interceptor.Outcome.ABORT;
import static com.predic8.membrane.core.interceptor.Outcome.CONTINUE;
import static com.predic8.membrane.core.resolver.ResolverMap.combine;
import static com.predic8.membrane.core.util.BeanDefinitionBasePathUtil.resolveBaseLocation;
import static com.predic8.membrane.core.util.FileUtil.startsWithSlash;
import static com.predic8.membrane.core.util.OSUtil.isWindowsAbsolutePath;
import static com.predic8.membrane.core.util.URIUtil.startsWithUriScheme;
import static com.predic8.membrane.core.util.text.TextUtil.escapeControlCharsForLog;
import static com.predic8.membrane.core.util.text.TextUtil.linkURL;

/**
 * @description Validates request and response message bodies against a schema. The schema type is selected by the
 * attribute you set, e.g. <code>wsdl</code> for SOAP messages, <code>schema</code> for XML against an XSD, or
 * <code>jsonSchema</code> for JSON or YAML. Exactly one schema must be configured; inside a
 * soapProxy the WSDL is taken from the proxy automatically. With a WSDL, SOAP header blocks can be validated as well. An
 * empty body passes; an invalid body is rejected with an
 * error response that lists what was wrong. Set <code>validationDetails</code> to <code>false</code> to reject with a
 * bare error instead, and <code>failureHandler</code> to control where the failure is logged. A validator shared by
 * several APIs uses one schema for all of them. If the APIs need different credentials to load it, give each API its own
 * validator. See
 * distribution/tutorials/xml/50-XSD-Schema-validation.yaml and
 * distribution/tutorials/soap/40-WSDL-Message-Validation.yaml.
 * <pre>
 * validator:
 *   wsdl: &lt;url&gt; | schema: &lt;url&gt; | jsonSchema: &lt;url&gt;   # choose one
 *   [ validationDetails: true | false ]   # default: true
 *   [ failureHandler: response | log ]    # default: response
 *   [ headers: none | bound | declared ]  # default: none, wsdl only
 *   [ requireBoundHeaders: true | false ] # default: false, wsdl only
 * </pre>
 * @topic 3. Security and Validation
 * @yaml
 * <pre><code>
 * api:
 *   port: 2000
 *   flow:
 *     - validator:
 *         jsonSchema: schema.json
 *   target:
 *     url: https://api.predic8.de
 * </code></pre>
 */
@MCElement(name = "validator")
public class ValidatorInterceptor extends AbstractInterceptor implements ApplicationContextAware {

    private static final Logger log = LoggerFactory.getLogger(ValidatorInterceptor.class);

    private String wsdl;
    private String schema;
    private String serviceName;
    private String jsonSchema;

    /**
     * Schema version e.g. JSON Schema version 04, 07, 2020-12
     * Could also be used for XML or WSDL schema versions later.
     */
    private String schemaVersion = "2020-12";

    private String schematron;
    private String failureHandler;
    private boolean skipFaults;
    private boolean validationDetails = true;
    private HeaderValidation headers = HeaderValidation.NONE;
    private boolean requireBoundHeaders;

    /**
     * Volatile, because adding or replacing an API at runtime initializes a shared validator again while others use it.
     */
    private volatile MessageValidator validator;
    private ResolverMap resourceResolver;
    private ApplicationContext applicationContext;

    private SchemaMappings schemaMappings;

    /**
     * WSDL service taken from the enclosing soapProxy, null if a schema is configured.
     */
    private WsdlService serviceOfSoapProxy;

    private record WsdlService(String wsdl, String name) {

        @Override
        public String toString() {
            return "service %s in %s".formatted(name, wsdl);
        }
    }

    public ValidatorInterceptor() {
        name = "validator";
    }

    @Override
    public void setApplicationContext(ApplicationContext applicationContext) throws BeansException {
        this.applicationContext = applicationContext;
    }

    @Override
    public void init() {
        super.init();
        resourceResolver = proxy instanceof SOAPProxy soapProxy ? soapProxy.getResolverMap() : router.getResolverMap();
        try {
            final var newService = getServiceOfSoapProxy();
            final var newValidator = getMessageValidator(newService);
            newValidator.init();
            // Assigned last: if loading the schema fails, APIs sharing this validator keep the working one, and it is
            // not bound to a service it never validated against
            serviceOfSoapProxy = newService;
            validator = newValidator;
        } catch (ConfigurationException e) {
            throw e;
        } catch (Exception e) {
            throw new ConfigurationException("Cannot create message validator: %s".formatted(e.getMessage()), e);
        }
        name = validator.getName();
        if (skipFaults && !validatesAgainstWsdl())
            throw new ConfigurationException("validator/@skipFaults only makes sense with validator/@wsdl.");
        if (headers != HeaderValidation.NONE && !validatesAgainstWsdl())
            throw new ConfigurationException("validator/@headers only makes sense with validator/@wsdl.");
        if (requireBoundHeaders && !validatesAgainstWsdl())
            throw new ConfigurationException("validator/@requireBoundHeaders only makes sense with validator/@wsdl.");
    }

    private boolean validatesAgainstWsdl() {
        return wsdl != null || serviceOfSoapProxy != null;
    }

    /**
     * @param service WSDL service of the enclosing soapProxy, null if there is none or a schema is configured
     */
    private MessageValidator getMessageValidator(@Nullable WsdlService service) throws Exception {
        if (wsdl != null) {
            if (schemaMappings != null)
                logIgnoringRefSchemas();
            return new WSDLValidator(resourceResolver, combine(router.getConfiguration().getUriFactory(), getBeanBaseLocation(), wsdl), serviceName, createFailureHandler(), skipFaults, errorDetailsPolicy(), headers, requireBoundHeaders);
        }
        if (schema != null) {
            if (schemaMappings != null)
                logIgnoringRefSchemas();
            return new XMLSchemaValidator(resourceResolver, combine(router.getConfiguration().getUriFactory(), getBeanBaseLocation(), schema), createFailureHandler(), errorDetailsPolicy());
        }
        if (jsonSchema != null) {
            return new JSONYAMLSchemaValidator(resourceResolver, combine(router.getConfiguration().getUriFactory(), getBeanBaseLocation(), jsonSchema), createFailureHandler(), schemaVersion, errorDetailsPolicy()) {{
                if(schemaMappings != null) setSchemaMappings(resolveSchemaMappingLocations());
            }};
        }
        if (schematron != null) {
            if (schemaMappings != null)
                logIgnoringRefSchemas();
            return new SchematronValidator(combine(router.getConfiguration().getUriFactory(), getBeanBaseLocation(), schematron), createFailureHandler(), resourceResolver, applicationContext, errorDetailsPolicy());
        }

        if (service != null) {
            name = "soap validator";
            return new WSDLValidator(resourceResolver, service.wsdl(), service.name(), createFailureHandler(), skipFaults, errorDetailsPolicy(), headers, requireBoundHeaders);
        }

        throw new RuntimeException("Validator is not configured properly. <validator> must have an attribute specifying the validator.");
    }

    private static void logIgnoringRefSchemas() {
        log.warn("Ignoring 'referenceSchemas': schema references are only supported for JSON/YAML validators");
    }

    /**
     * Resolves each relative mapped location against the configuration file that declares the
     * mapping entry, like {@code jsonSchema}. For mappings or entries referenced from a component in
     * another file, that is the component's file. Absolute filesystem paths stay local files, even
     * when the configuration comes from the classpath or a URL. Locations with a scheme, like URLs or
     * {@code catalog:animal} for a custom resolver, are kept.
     */
    private Map<String, String> resolveSchemaMappingLocations() {
        final var resolved = new HashMap<String, String>();
        schemaMappings.getSchemas().forEach(schema ->
                resolved.put(schema.getId(), resolveSchemaMappingLocation(resolveBaseLocation(schema, router), schema.getLocation())));
        return resolved;
    }

    private String resolveSchemaMappingLocation(String baseLocation, String location) {
        if (startsWithSlash(location) || isWindowsAbsolutePath(location) || startsWithUriScheme(location))
            return location;
        return combine(router.getConfiguration().getUriFactory(), baseLocation, location);
    }

    private @Nullable WsdlService getServiceOfSoapProxy() {
        if (wsdl != null || schema != null || jsonSchema != null || schematron != null) return null;
        if (!(proxy instanceof SOAPProxy soapProxy)) return null;
        final var location = combine(router.getConfiguration().getUriFactory(), resolveBaseLocation(soapProxy, router), soapProxy.getResolvedWsdl());
        final var service = new WsdlService(location, serviceName != null ? serviceName : soapProxy.getSelectedServiceName());
        // Reinitializing a proxy calls init() again with the same service
        if (serviceOfSoapProxy != null && !serviceOfSoapProxy.equals(service))
            throw new ConfigurationException("""
                    A validator without a schema is shared by soapProxies with different WSDL services: %s and %s. \
                    It can validate against one service only. Use a separate validator for each soapProxy.""".formatted(serviceOfSoapProxy, service));
        return service;
    }

    private ErrorDetailsPolicy errorDetailsPolicy() {
        return new ErrorDetailsPolicy(validationDetails, router.getConfiguration().isProduction());
    }

    @Override
    public Outcome handleRequest(Exchange exc) {
        return handleInternal(exc, REQUEST);
    }

    @Override
    public Outcome handleResponse(Exchange exc) {
        return handleInternal(exc, RESPONSE);
    }

    private Outcome handleInternal(Exchange exc, Flow flow) {
        try {
            if (exc.getMessage(flow).isBodyEmpty())
                return CONTINUE;
        } catch (MessageException e) {
            return reportBodyFailure(exc, e);
        }

        try {
            return validator.validateMessage(exc, flow);
        } catch (MessageException e) {
            // Reached through the SOAP sniff in SOAPUtil, which rethrows rather than reporting a body
            // it could not read as "not SOAP". Answering it below would call it a validation error.
            return reportBodyFailure(exc, e);
        } catch (Exception e) {
            log.error("", e);
            internal(router.getConfiguration().isProduction(),getDisplayName())
                    .detail("Error validating message")
                    .addSubSee("generic")
                    .internal("validator", validator.getName())
                    .exception(e)
                    .buildAndSetResponse(exc);
            return ABORT;
        }
    }

    /**
     * A body that could not be read is not a validation verdict on it. Which end of the exchange it is
     * charged to is decided centrally: this runs in both flows, so the exception decides rather than
     * the flow it surfaced in. Logged at info without a stack trace if the message explains the failure,
     * since a sender or backend that keeps sending such bodies would otherwise fill the log with
     * stack traces for its own mistake.
     */
    private Outcome reportBodyFailure(Exchange exc, MessageException e) {
        if (e.isRequestFailure(exc))
            log.info("Could not read the request body: {}", escapeControlCharsForLog(e.getMessage()));
        else if (e.exceptionMessageIsSufficient())
            log.info("Could not read the response body: {}", escapeControlCharsForLog(e.getMessage()));
        else
            log.error("Could not read the response body.", e);
        bodyFailure(router.getConfiguration().isProduction(), getDisplayName(), exc, e)
                .buildAndSetResponse(exc);
        return ABORT;
    }

    /**
     * @description WSDL (URL or file) to validate SOAP request and response messages against.
     * @example http://predic8.com/material/ArticleService?wsdl
     */
    @MCAttribute
    public void setWsdl(String wsdl) {
        this.wsdl = wsdl;
    }

    public String getWsdl() {
        return wsdl;
    }

    public String getSchema() {
        return schema;
    }

    /**
     * @description XSD schema (URL or file) to validate XML message bodies against.
     * @example http://www.predic8.com/schemas/order.xsd
     */
    @MCAttribute
    public void setSchema(String schema) {
        this.schema = schema;
    }

    public String getFailureHandler() {
        return failureHandler;
    }

    /**
     * @description Where a validation failure is reported in addition to the error response.
     * <code>log</code> writes the details to the log, <code>response</code> does not. What the client receives is
     * controlled by <code>validationDetails</code>.
     * @default response
     * @example log
     */
    @MCAttribute
    public void setFailureHandler(String failureHandler) {
        this.failureHandler = failureHandler;
    }

    public String getJsonSchema() {
        return jsonSchema;
    }

    /**
     * @description JSON Schema (URL or file) to validate JSON or YAML message bodies against.
     * @example order.schema.json
     */
    @MCAttribute
    public void setJsonSchema(String jsonSchema) {
        this.jsonSchema = jsonSchema;
    }

    public String getSchemaVersion() {
        return schemaVersion;
    }

    /**
     * @description JSON Schema draft to validate against. Applies only to <code>jsonSchema</code>.
     * @example 04, 05, 06, 07, 2019-09, 2020-12
     * @default 2020-12
     */
    @MCAttribute
    public void setSchemaVersion(String version) {
        this.schemaVersion = version;
    }

    public String getSchematron() {
        return schematron;
    }

    /**
     * @description Schematron schema (URL or file) to validate XML message bodies against. Supported is Schematron 1.5
     * with the namespace <code>http://www.ascc.net/xml/schematron</code> and XPath 1.0 expressions. ISO Schematron is
     * not supported. A message is rejected if an <code>assert</code> fails. A <code>report</code> does not reject it.
     * @example animals.sch
     */
    @MCAttribute
    public void setSchematron(String schematron) {
        this.schematron = schematron;
    }

    public boolean isValidationDetails() {
        return validationDetails;
    }

    /**
     * @description Whether validation error responses list what was wrong with the message. Set to <code>false</code>
     * to reject with a bare error instead. The details are not hidden by production mode, because the schema a message
     * is validated against is public.
     * @default true
     * @example false
     */
    @MCAttribute
    public void setValidationDetails(boolean validationDetails) {
        this.validationDetails = validationDetails;
    }

    public boolean isSkipFaults() {
        return skipFaults;
    }

    /**
     * @description Whether to skip validation of SOAP fault messages. Only valid together with <code>wsdl</code>.
     * @default false
     */
    @MCAttribute
    public void setSkipFaults(boolean skipFaults) {
        this.skipFaults = skipFaults;
    }

    public HeaderValidation getHeaders() {
        return headers;
    }

    /**
     * @description Which SOAP header blocks are validated. Only valid together with <code>wsdl</code>.
     * <code>none</code> validates no header blocks. <code>bound</code> validates the header blocks the WSDL binding
     * declares via <code>soap:header</code>, for requests those on the input of any of the service's operations, for
     * responses those on the output, and for faults those it declares via <code>soap:headerfault</code>.
     * <code>declared</code> validates in addition every header block whose element is declared globally in the WSDL's
     * schemas, even if the binding does not mention it. Header blocks without such a declaration, e.g. WS-Security, are
     * never validated, even if the binding mentions them.
     * @default none
     * @example bound
     */
    @MCAttribute
    public void setHeaders(HeaderValidation headers) {
        this.headers = headers;
    }

    public boolean isRequireBoundHeaders() {
        return requireBoundHeaders;
    }

    /**
     * @description Whether a SOAP message must carry the header blocks the WSDL binding declares via
     * <code>soap:header</code> for its operation: a request those on the operation's input, a response those on its
     * output. A message missing one is rejected. If the body element belongs to several operations, e.g. of two ports,
     * only the header blocks all of them declare are required. Faults need no header blocks. Only valid together with
     * <code>wsdl</code>; works with every value of <code>headers</code>, which controls whether the header blocks are
     * also validated.
     * @default false
     * @example true
     */
    @MCAttribute
    public void setRequireBoundHeaders(boolean requireBoundHeaders) {
        this.requireBoundHeaders = requireBoundHeaders;
    }

    public String getServiceName() {
        return serviceName;
    }

    /**
     * @description Name of a service element in the WSDL. When set, messages are validated against that service only.
     * If omitted, messages are validated against all services of the WSDL. A validator that takes the WSDL from a
     * soapProxy uses the service of the soapProxy instead.
     * @example ArticleService
     */
    @MCAttribute
    public void setServiceName(String serviceName) {
        this.serviceName = serviceName;
    }


    public void setResourceResolver(ResolverMap resourceResolver) {
        this.resourceResolver = resourceResolver;
    }

    @Override
    public String getShortDescription() {
        return validator.getInvalid() + " of " + (validator.getValid() + validator.getInvalid()) + " messages have been invalid.";
    }

    @Override
    public String getLongDescription() {
        StringBuilder sb = new StringBuilder(getShortDescription());
        sb.deleteCharAt(sb.length() - 1);
        sb.append(" according to ");
        if (validatesAgainstWsdl()) {
            sb.append("the WSDL at <br/>");
            sb.append(linkURL(wsdl != null ? wsdl : serviceOfSoapProxy.wsdl()));
        }
        if (schema != null) {
            sb.append("the XML Schema at <br/>");
            sb.append(linkURL(schema));
        }
        if (jsonSchema != null) {
            sb.append("the JSON Schema at <br/>");
            sb.append(linkURL(jsonSchema));
        }
        if (schematron != null) {
            sb.append("the Schematron at <br/>");
            sb.append(linkURL(schematron));
        }
        sb.append(" .");
        return sb.toString();
    }

    public interface FailureHandler {
        FailureHandler VOID = (message, exc) -> {
        };

        void handleFailure(String message, Exchange exc);
    }

    private FailureHandler createFailureHandler() {
        if (failureHandler == null || failureHandler.equals("response"))
            return (msg,exchange) -> {};
        if (failureHandler.equals("log"))
            return (message, exc) -> log.info("Validation failure: {}", message);
        throw new IllegalArgumentException("Unknown failureHandler type: " + failureHandler);
    }

    /**
     * @description Additional schemas referenced from the main schema, mapped by their URI. Supported only for
     * <code>jsonSchema</code>; ignored by the WSDL, XSD, and Schematron validators.
     */
    @MCChildElement
    public void setReferenceSchemas(SchemaMappings schemaMappings) {
        this.schemaMappings = schemaMappings;
    }

    public SchemaMappings getReferenceSchemas() {
        return schemaMappings;
    }

}
