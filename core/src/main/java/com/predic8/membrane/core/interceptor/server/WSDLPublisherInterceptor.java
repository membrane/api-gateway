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
package com.predic8.membrane.core.interceptor.server;

import com.predic8.membrane.annot.*;
import com.predic8.membrane.core.exchange.*;
import com.predic8.membrane.core.http.*;
import com.predic8.membrane.core.interceptor.*;
import com.predic8.membrane.core.proxies.*;
import com.predic8.membrane.core.resolver.*;
import com.predic8.membrane.core.util.*;
import com.predic8.membrane.core.ws.relocator.Relocator.*;
import org.jetbrains.annotations.*;
import org.slf4j.*;

import javax.annotation.concurrent.*;
import java.io.*;
import java.net.*;
import java.util.*;

import static com.predic8.membrane.core.exceptions.ProblemDetails.*;
import static com.predic8.membrane.core.http.MimeType.*;
import static com.predic8.membrane.core.http.Response.*;
import static com.predic8.membrane.core.interceptor.Outcome.*;
import static com.predic8.membrane.core.resolver.ResolverMap.*;
import static com.predic8.membrane.core.util.URLParamUtil.DuplicateKeyOrInvalidFormStrategy.*;

/**
 * @description <p>
 * The <i>wsdlPublisher</i> serves WSDL files (and attached XML Schema Documents), if your
 * backend service does not already do so.
 * </p>
 * <p>Used as an example in <a href="https://github.com/membrane/api-gateway/blob/master/distribution/tutorials/soap/90-Manual-SOAPProxy.yaml">tutorials/soap/90-Manual-SOAPProxy.yaml</a>.</p>
 * @yaml <pre><code>
 * api:
 *   port: 2000
 *   path:
 *     uri: /material/*
 *   flow:
 *     - wsdlPublisher:
 *         wsdl: /WEB-INF/wsdl/ArticleService.wsdl
 *     - validator:
 *         wsdl: /WEB-INF/wsdl/ArticleService.wsdl
 *   target:
 *     url: https://api.predic8.de
 * </code></pre>
 * @topic 6. Web Services with SOAP and WSDL
 */
@MCElement(name = "wsdlPublisher")
public class WSDLPublisherInterceptor extends AbstractInterceptor {

    private static final Logger log = LoggerFactory.getLogger(WSDLPublisherInterceptor.class);
    private WebServerInterceptor webServerInterceptor;

    private SOAPProxy soapProxy;

    private String wsdl;

    /**
     * Within a soapProxy, the proxy's resolver, so documents are fetched with its WSDL HTTP client settings.
     */
    private ResolverMap resolverMap;

    public WSDLPublisherInterceptor() {
        name = "wsdl publisher";
    }

    /**
     * Note that this class fulfills two purposes:
     * <p>
     * During the initial processDocuments() run, the XSDs are enumerated.
     * <p>
     * During later runs (as well as the initial run, but that result is discarded),
     * the documents are rewritten.
     */
    private final class RelativePathRewriter implements PathRewriter {
        private final Exchange exc;
        private final String resource;

        private RelativePathRewriter(Exchange exc, String resource) {
            this.exc = exc;
            this.resource = resource;
        }

        @Override
        public String rewrite(String path) {
            try {
                if (!path.contains("://") && !path.startsWith("/")) {
                    path = combine(resource, path);
                }
                return "./%s?xsd=%s".formatted(URLUtil.getNameComponent(router.getConfiguration().getUriFactory(), exc.getDestinations().getFirst()), resolveToNumber(path));
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }

        private @NotNull String resolveToNumber(String path) {
            synchronized (paths) {
                if (pathsReverse.containsKey(path)) {
                    return pathsReverse.get(path).toString();
                }
                int n = paths.size() + 1;
                paths.put(n, path);
                pathsReverse.put(path, n);
                documentsToProcess.add(path);
                return Integer.toString(n);
            }
        }
    }

    @Override
    public void init() {
        super.init();
        webServerInterceptor = new WebServerInterceptor();
        webServerInterceptor.init(router);
        resolverMap = soapProxy != null ? soapProxy.getResolverMap() : router.getResolverMap();

        // inherit wsdl="..." from SoapProxy
        if (wsdl != null)
            return;
        getWSDLFromEmbeddingSOAPProxy();
    }

    @GuardedBy("paths")
    private final Map<Integer, String> paths = new HashMap<>();

    @GuardedBy("paths")
    private final Map<String, Integer> pathsReverse = new HashMap<>();

    @GuardedBy("paths")
    private final Queue<String> documentsToProcess = new LinkedList<>();

    private void processDocuments(Exchange exc) {
        // exc.response is only temporarily used so we can call the WSDLInterceptor
        // exc.response is set to garbage and should be discarded after this method
        synchronized (paths) {
            try {
                while (true) {
                    var doc = documentsToProcess.poll();
                    if (doc == null)
                        break;
                    log.debug("processing: {}", doc);
                    exc.setResponse(webServerInterceptor.createResponse(resolverMap, doc));
                    var wi = new WSDLInterceptor();
                    wi.setRewriteEndpoint(false);
                    wi.setPathRewriter(new RelativePathRewriter(exc, doc));
                    wi.handleResponse(exc);
                }
            } catch (Exception e) {
                log.error("Could not recursively load all documents referenced by {}.", wsdl, e);
            }
        }
    }

    public String getWsdl() {
        return wsdl;
    }

    /**
     * @description The WSDL (URL or file).
     * @example /WEB-INF/wsdl/ArticleService.wsdl
     */
    @MCAttribute
    public void setWsdl(String wsdl) {
        this.wsdl = wsdl;
        synchronized (paths) {
            paths.clear();
            pathsReverse.clear();
            documentsToProcess.clear();
            documentsToProcess.add(wsdl);
        }
    }

    private void getWSDLFromEmbeddingSOAPProxy() {
        if (soapProxy == null) {
            throw new ConfigurationException("<wsdlPublisher> can only be used within a <soapProxy> or needs to declare <wsdlPublisher wsdl='...'>");
        }
        wsdl = soapProxy.getResolvedWsdl();
        setWsdl(wsdl);
    }

    @Override
    public Outcome handleRequest(final Exchange exc) {
        try {
            return handleRequestInternal(exc);
        } catch (Exception e) {
            log.error("", e);
            internal(router.getConfiguration().isProduction(), getDisplayName())
                    .detail("Could not return WSDL document!")
                    .exception(e)
                    .buildAndSetResponse(exc);
            return ABORT;
        }
    }

    private Outcome handleRequestInternal(final Exchange exc) throws Exception {
        if (!exc.getRequest().isGETRequest())
            return CONTINUE;

        try {
            String resource = null;
            if (isRequestForWSDL(exc)) {
                processDocuments(exc);
                exc.setResponse(webServerInterceptor.createResponse(resolverMap, resource = combine(getBeanBaseLocation(), wsdl)));
                exc.getResponse().getHeader().setContentType(TEXT_XML);
            }
            if (exc.getRequest().getUri().contains("?xsd=")) {
                var params = getParams(exc);
                if (params.containsKey("xsd")) {
                    var n = Integer.parseInt(params.get("xsd"));
                    String path;
                    processDocuments(exc);
                    synchronized (paths) {
                        if (!paths.containsKey(n)) {
                            exc.setResponse(forbidden("Unknown parameter. You may only retrieve documents referenced by the WSDL.").build());
                            return ABORT;
                        }
                        path = paths.get(n);
                    }
                    exc.setResponse(webServerInterceptor.createResponse(resolverMap, resource = path));
                    exc.getResponse().getHeader().setContentType(TEXT_XML);
                }
            }
            if (resource != null) {
                var wi = new WSDLInterceptor();
                wi.setRewriteEndpoint(false);
                wi.setPathRewriter(new RelativePathRewriter(exc, combine(getBeanBaseLocation(), resource)));
                wi.init(router);
                wi.handleResponse(exc);
                return RETURN;
            }
        } catch (NumberFormatException e) {
            exc.setResponse(HttpUtil.setHTMLErrorResponse(Response.badRequest(), "Bad parameter format.", ""));
            return ABORT;
        } catch (ResourceRetrievalException e) {
            exc.setResponse(notFound().build());
            return ABORT;
        }

        return CONTINUE;
    }

    private Map<String, String> getParams(Exchange exc) throws URISyntaxException, IOException {
        return URLParamUtil.getParams(router.getConfiguration().getUriFactory(), exc, ERROR);
    }

    private static boolean isRequestForWSDL(Exchange exc) {
        return exc.getRequest().getUri().endsWith("?wsdl") || exc.getRequest().getUri().endsWith("?WSDL");
    }

    @Override
    public String getShortDescription() {
        return "Publishes the WSDL at %s under \"?wsdl\" (as well as its dependent schemas under similar URLs).".formatted(wsdl);
    }

    public void setSoapProxy(SOAPProxy soapProxy) {
        this.soapProxy = soapProxy;
    }

}
