/* Copyright 2013 predic8 GmbH, www.predic8.com

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

   http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License. */

package com.predic8.membrane.core.interceptor.administration;

import com.fasterxml.jackson.core.JsonGenerator;
import com.predic8.membrane.core.exchange.AbstractExchange;
import com.predic8.membrane.core.exchange.ExchangeState;
import com.predic8.membrane.core.exchange.ExchangesUtil;
import com.predic8.membrane.core.exchangestore.ClientStatistics;
import com.predic8.membrane.core.exchangestore.ExchangeQueryResult;
import com.predic8.membrane.core.http.HeaderField;
import com.predic8.membrane.core.http.Message;
import com.predic8.membrane.core.http.Response;
import com.predic8.membrane.core.http.Response.ResponseBuilder;
import com.predic8.membrane.core.interceptor.adminapi.AdminApiInterceptor;
import com.predic8.membrane.core.interceptor.rest.QueryParameter;
import com.predic8.membrane.core.interceptor.rest.RESTInterceptor;
import com.predic8.membrane.core.interceptor.statistics.util.JDBCUtil;
import com.predic8.membrane.core.proxies.AbstractServiceProxy;
import com.predic8.membrane.core.proxies.Proxy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.URLEncoder;
import java.util.Collections;
import java.util.LinkedList;
import java.util.List;

import static com.predic8.membrane.core.http.Header.*;
import static com.predic8.membrane.core.http.MimeType.TEXT_HTML_UTF8;
import static com.predic8.membrane.core.http.MimeType.TEXT_PLAIN_UTF8;
import static com.predic8.membrane.core.http.Response.noContent;
import static com.predic8.membrane.core.http.Response.ok;
import static com.predic8.membrane.core.interceptor.administration.RuleUtil.getRuleIdentifier;
import static com.predic8.membrane.core.transport.http2.Http2ServerHandler.HTTP2_SERVER;
import static com.predic8.membrane.core.util.ComparatorFactory.getAbstractServiceProxyComparator;
import static com.predic8.membrane.core.util.ComparatorFactory.getClientStatisticsComparator;
import static com.predic8.membrane.core.util.xml.XMLTextUtil.formatXML;
import static java.net.URLEncoder.encode;
import static java.nio.charset.StandardCharsets.UTF_8;

@SuppressWarnings("unused")
public class AdminRESTInterceptor extends RESTInterceptor {

	@SuppressWarnings("unused")
	private static final Logger log = LoggerFactory.getLogger(AdminRESTInterceptor.class.getName());

	private boolean useXForwardedForAsClientAddr;

	public AdminRESTInterceptor() {
		name = "admin rest";
	}

	@Mapping("/admin/rest/clients(/?\\?.*)?")
	public Response getClients(QueryParameter params, String relativeRootPath) throws Exception {
		final List<? extends ClientStatistics> clients = getRouter().getExchangeStore().getClientStatistics();

		clients.sort(getClientStatisticsComparator(params.getString("sort", "name"),
				params.getString("order", "asc")));

		int offset = params.getInt("offset", 0);

		return json(gen -> {
			gen.writeStartObject();
			gen.writeArrayFieldStart("clients");
			for (ClientStatistics s : clients.subList(offset,
					Math.min(offset + getMax(params, clients), clients.size()))) {
				gen.writeStartObject();
				gen.writeStringField("name", s.getClient());
				gen.writeNumberField("count", s.getCount());
				gen.writeNumberField("min", s.getMinDuration());
				gen.writeNumberField("max", s.getMaxDuration());
				gen.writeNumberField("avg", s.getAvgDuration());
				gen.writeEndObject();
			}
			gen.writeEndArray();
			gen.writeNumberField("total", clients.size());
			gen.writeEndObject();
		});
	}

	private static int getMax(QueryParameter params, List<? extends ClientStatistics> clients) {
		return params.getInt("max", clients.size());
	}


	@Mapping("/admin/rest/proxies(/?\\?.*)?")
	public Response getProxies(final QueryParameter params, String relativeRootPath) throws Exception {
		final List<AbstractServiceProxy> proxies = getServiceProxies();

		if ("order".equals(params.getString("sort"))) {
			if (params.getString("order", "asc").equals("desc"))
				Collections.reverse(proxies);
		} else {
			proxies.sort(getAbstractServiceProxyComparator(params.getString("sort", "name"),
					params.getString("order", "asc")));
		}

		final int offset = params.getInt("offset", 0);
		int max = params.getInt("max", proxies.size());

		final List<AbstractServiceProxy> paginated = proxies.subList(offset,
				Math.min(offset + max, proxies.size()));

		return json(gen -> {
			gen.writeStartObject();
			gen.writeArrayFieldStart("proxies");
			int i = offset;
			if (params.getString("order", "asc").equals("desc"))
				i = proxies.size() - i + 1;
			for (AbstractServiceProxy p : paginated) {
				gen.writeStartObject();
				gen.writeNumberField("order", i += params.getString("order", "asc").equals("desc") ? -1 : 1);
				gen.writeStringField("name", p.toString());
				gen.writeStringField("proxyId", getRuleIdentifier(router, p));
				gen.writeBooleanField("active", p.isActive());
				if (!p.isActive())
					gen.writeStringField("error", p.getErrorState());
				gen.writeNumberField("listenPort", p.getKey().getPort());
				gen.writeStringField("virtualHost", p.getKey().getHost());
				gen.writeStringField("method", p.getKey().getMethod());
				gen.writeStringField("path", p.getKey().getPath());
				gen.writeStringField("targetHost", p.getTargetHost());
				gen.writeNumberField("targetPort", p.getTargetPort());
				gen.writeNumberField("count", p.getStatisticCollector().getCount());
				gen.writeObjectFieldStart("actions");
				if (!isReadOnly()) {
					gen.writeStringField("delete", "/admin/service-proxy/delete?name="+ encode(getRuleIdentifier(router, p), UTF_8));
				}
				if (!p.isActive())
					gen.writeStringField("start", "/admin/service-proxy/start?name="+ encode(getRuleIdentifier(router, p), UTF_8));
				gen.writeEndObject();
				gen.writeEndObject();
			}
			gen.writeEndArray();
			gen.writeNumberField("total", proxies.size());
			gen.writeEndObject();
		});
	}

	@Mapping("/admin/rest/exchanges/(-?\\d+)/(response|request)/raw")
	public Response getRaw(QueryParameter params, String relativeRootPath) {
		AbstractExchange exc = router.getExchangeStore().getExchangeById(params.getGroupLong(1));

		if (exc== null) {
			return Response.notFound().build();
		}

		Message msg = params.getGroup(2).equals("response")?exc.getResponse():exc.getRequest();

		if (msg == null) {
			return noContent().build();
		}
		return ok().contentType(TEXT_PLAIN_UTF8).body(msg.getBodyAsStringDecoded()).build();
	}

	@Mapping("/admin/web/exchanges/(-?\\d+)/(response|request)/body")
	public Response getBeautifiedBody(QueryParameter params, String relativeRootPath) throws Exception {
		AbstractExchange exc = router.getExchangeStore().getExchangeById(params.getGroupLong(1));

		if (exc== null) {
			return Response.notFound().build();
		}

		Message msg = params.getGroup(2).equals("response")?exc.getResponse():exc.getRequest();

		if (msg== null || msg.isBodyEmpty()) {
			return noContent().build();
		}
		try (final var body = msg.getBodyAsStreamDecoded()) {
			return ok().contentType(TEXT_HTML_UTF8)
				.body(formatXML(body, true))
				.build();
		}
	}

	@Mapping("/admin/rest/exchanges/(-?\\d+)/(response|request)/body")
	public Response getRequestBody(QueryParameter params, String relativeRootPath) throws Exception {
		AbstractExchange exc = router.getExchangeStore().getExchangeById(params.getGroupLong(1));

		if (exc== null) {
			return Response.notFound().build();
		}

		Message msg = params.getGroup(2).equals("response")?exc.getResponse():exc.getRequest();
		String ct = params.getGroup(2).equals("response")?exc.getResponseContentType():exc.getRequestContentType();

		if (msg== null || msg.isBodyEmpty()) {
			return noContent().build();
		}
		// The body is attacker-controlled: never let it render as a document on the admin origin.
		ResponseBuilder rb = ok().contentType(ct).body(msg.getBodyAsStream(), false)
				.header(CONTENT_DISPOSITION, "attachment")
				.header(X_CONTENT_TYPE_OPTIONS, "nosniff")
				.header(CONTENT_SECURITY_POLICY, "sandbox");
		final var codings = msg.getHeader().getContentCodings();
		if (!codings.isEmpty())
			rb.header(CONTENT_ENCODING, String.join(", ", codings));
		return rb.build();
	}

	@Mapping("/admin/rest/exchanges/(-?\\d+)/(response|request)/header")
	public Response getRequestHeader(QueryParameter params, String relativeRootPath) throws Exception {
		final AbstractExchange exc = router.getExchangeStore().getExchangeById(params.getGroupLong(1));

		if (exc== null) {
			return Response.notFound().build();
		}

		final Message msg = params.getGroup(2).equals("response")?exc.getResponse():exc.getRequest();

		if (msg== null) {
			return noContent().build();
		}

		return json(gen -> {
			gen.writeStartObject();
			gen.writeArrayFieldStart("headers");
			for (HeaderField hf : msg.getHeader().getAllHeaderFields()) {
				gen.writeStartObject();
				gen.writeStringField("name", hf.getHeaderName().toString());
				gen.writeStringField("value", hf.getValue());
				gen.writeEndObject();
			}
			gen.writeEndArray();
			gen.writeEndObject();
		});
	}

	@Mapping("/admin/rest/exchanges/(-?\\d+)")
	public Response getExchange(QueryParameter params, String relativeRootPath) throws Exception {

		final AbstractExchange exc = router.getExchangeStore().getExchangeById(params.getGroupLong(1));

		if (exc== null) {
			return Response.notFound().build();
		}

		return json(gen -> writeExchange(exc, gen, true));
	}

	@Mapping("/admin/rest/exchanges(/?\\?.*)?")
	public Response getExchanges(QueryParameter params, String relativeRootPath) throws Exception {

		if (params.getString("waitForModification") != null) {
			getRouter().getExchangeStore().waitForModification(params.getLong("waitForModification"));
		}

		ExchangeQueryResult res = getRouter().getExchangeStore().getFilteredSortedPaged(params, useXForwardedForAsClientAddr);

		return json(gen -> {
			gen.writeStartObject();
			gen.writeArrayFieldStart("exchanges");
			for (AbstractExchange e : res.getExchanges()) {
				writeExchange(e, gen, false);
			}
			gen.writeEndArray();
			gen.writeNumberField("total", res.getCount());
			gen.writeNumberField("lastModified", res.getLastModified());
			gen.writeEndObject();
		});
	}

	private void writeExchange(AbstractExchange exc, JsonGenerator gen, boolean detail) throws IOException {
		gen.writeStartObject();
		gen.writeNumberField("id", exc.getId());
		if (exc.getResponse() != null) {
			gen.writeNumberField("statusCode", exc.getResponse().getStatusCode());
			if (exc.getResponseContentLength() != -1) {
				gen.writeNumberField("respContentLength", exc.getResponseContentLength());
			} else {
				gen.writeNullField("respContentLength");
			}
		} else {
			gen.writeNullField("statusCode");
			gen.writeNullField("respContentLength");
		}

		gen.writeStringField("time", ExchangesUtil.getTime(exc));
		if (exc.getProxy() != null) {
			gen.writeStringField("proxy", exc.getProxy().toString());
			gen.writeStringField("proxyId", getRuleIdentifier(router, exc.getProxy()));
			gen.writeNumberField("listenPort", exc.getProxy().getKey().getPort());
		} else {
			gen.writeStringField("proxy", "UNKNOWN");
			gen.writeNullField("proxyId");
			gen.writeNullField("listenPort");
		}

		if (exc.getRequest() != null) {
			gen.writeStringField("method", exc.getRequest().getMethod());
			gen.writeStringField("path", exc.getRequest().getUri());
			gen.writeStringField("reqContentType", exc.getRequestContentType());
			gen.writeStringField("protocol", exc.getProperty(HTTP2_SERVER) != null ? "2" : exc.getRequest().getVersion());
		} else {
			gen.writeNullField("method");
			gen.writeNullField("path");
			gen.writeNullField("reqContentType");
			gen.writeStringField("protocol", exc.getProperty(HTTP2_SERVER) != null ? "2" : null);
		}

		gen.writeStringField("client", getClientAddr(useXForwardedForAsClientAddr, exc));
		gen.writeStringField("server", exc.getServer());
		gen.writeNumberField("serverPort", getServerPort(exc));

		if (exc.getRequest() != null && exc.getRequestContentLength() != -1) {
			gen.writeNumberField("reqContentLength", exc.getRequestContentLength());
		} else {
			gen.writeNullField("reqContentLength");
		}

		gen.writeStringField("respContentType", exc.getResponseContentType());

		if (exc.getStatus() == ExchangeState.RECEIVED || exc.getStatus() == ExchangeState.COMPLETED) {
			if (exc.getResponse() != null && exc.getResponseContentLength() != -1) {
				gen.writeNumberField("respContentLength", exc.getResponseContentLength());
			} else {
				gen.writeNullField("respContentLength");
			}
		} else {
			gen.writeStringField("respContentLength", "Not finished");
		}

		gen.writeNumberField("duration", exc.getTimeResReceived() - exc.getTimeReqSent());
		gen.writeStringField("msgFilePath", JDBCUtil.getFilePath(exc));

		if (detail)
			writeExchangeDetailFields(exc, gen);

		gen.writeEndObject();
	}

	private static void writeExchangeDetailFields(AbstractExchange exc, JsonGenerator gen) throws IOException {
		List<String> destinations = exc.getDestinations();
		if (destinations != null) {
			gen.writeArrayFieldStart("destinations");
			for (String destination : destinations) {
				if (destination == null)
					gen.writeNull();
				else
					gen.writeString(destination);
			}
			gen.writeEndArray();
		}
		if (exc.getNodeStatusTracker() != null) {
			int[] nodeStatusCodes = exc.getNodeStatusTracker().getNodeStatusCodes();
			if (nodeStatusCodes != null) {
				gen.writeArrayFieldStart("nodeStatusCodes");
				for (int statusCode : nodeStatusCodes) {
					gen.writeNumber(statusCode);
				}
				gen.writeEndArray();
			}
			Exception[] nodeExceptions = exc.getNodeStatusTracker().getNodeExceptions();
			if (nodeExceptions != null) {
				gen.writeArrayFieldStart("nodeExceptions");
				for (Exception ex : nodeExceptions) {
					if (ex == null || ex.getMessage() == null)
						gen.writeNull();
					else
						gen.writeString(ex.getMessage());
				}
				gen.writeEndArray();
			}
		}
	}

	public static String getClientAddr(boolean useXForwardedForAsClientAddr, AbstractExchange exc) {
        return AdminApiInterceptor.getClientAddr(useXForwardedForAsClientAddr, exc);
	}

	private int getServerPort(AbstractExchange exc) {
		return exc.getProxy()instanceof AbstractServiceProxy?((AbstractServiceProxy) exc.getProxy()).getTargetPort():-1;
	}

	private List<AbstractServiceProxy> getServiceProxies() {
		List<AbstractServiceProxy> rules = new LinkedList<>();
		for (Proxy r : router.getRuleManager().getRules()) {
			if (!(r instanceof AbstractServiceProxy)) continue;
			rules.add((AbstractServiceProxy) r);
		}
		return rules;
	}

	public boolean isUseXForwardedForAsClientAddr() {
		return useXForwardedForAsClientAddr;
	}

	public void setUseXForwardedForAsClientAddr(boolean useXForwardedForAsClientAddr) {
		this.useXForwardedForAsClientAddr = useXForwardedForAsClientAddr;
	}
}
