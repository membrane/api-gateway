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

package com.predic8.membrane.core.exchange;

import com.predic8.membrane.core.exchangestore.*;
import com.predic8.membrane.core.http.*;
import com.predic8.membrane.core.interceptor.*;
import com.predic8.membrane.core.interceptor.Interceptor.*;
import com.predic8.membrane.core.interceptor.balancer.*;
import com.predic8.membrane.core.model.*;
import com.predic8.membrane.core.proxies.*;
import com.predic8.membrane.core.proxies.Proxy;
import org.slf4j.*;

import java.net.*;
import java.text.*;
import java.util.*;

import static com.predic8.membrane.core.exchange.ExchangeState.*;
import static com.predic8.membrane.core.util.URLUtil.getSchemeAndAuthority;
import static com.predic8.membrane.core.util.URLUtil.removeUserInfo;

public abstract class AbstractExchange {
	private static final Logger log = LoggerFactory.getLogger(AbstractExchange.class.getName());

	protected Request request;
	private Response response;

	private String originalRequestUri;

	private Calendar time = Calendar.getInstance();
	private String errMessage = "";
	private final Set<IExchangeViewerListener> exchangeViewerListeners = new HashSet<>();
	private final Set<IExchangesStoreListener> exchangesStoreListeners = new HashSet<>();

	protected Proxy proxy;

	protected Map<String, Object> properties = new HashMap<>();

	private ExchangeState status = STARTED;

	private boolean forceToStop = false;


	private long tReqSent;

	private long tReqReceived;

	private long tResSent;

	private long tResReceived;

	private List<String> destinations = new ArrayList<>();

	private String usedDestination;


	private String remoteAddr;
	private String remoteAddrIp;

	private ArrayList<Interceptor> interceptorStack = new ArrayList<>(10);

	private ExchangeNodeStatusTracker nodeStatusTracker;

	private int estimatedHeapSize = -1;

	public AbstractExchange() {}

	/**
	 * For HttpResendRunnable
	 */
	public AbstractExchange(AbstractExchange original) {
		properties = new HashMap<>(original.properties);
		originalRequestUri = original.originalRequestUri;
		destinations.addAll(original.getDestinations());
		proxy = original.getProxy();
	}

	public void setStatus(ExchangeState state) {
		this.status = state;
	}

	public ExchangeState getStatus() {
		return status;
	}

	public Calendar getTime() {
		return time;
	}

	public void setTime(Calendar time) {
		this.time = time;
	}

	public Request getRequest() {
		return request;
	}

	public void setRequest(Request request) {

		if (this.request == request) return; // Setting the current message again changes nothing and must keep its body.
		if (this.request != null) this.request.discardBody(); // Drain the previous message body to avoid unread bytes on keep-alive connections.

		this.request = request;
		if (this.request != null) {
			this.request.setErrorMessage(errMessage);
		}
		for (IExchangeViewerListener listener : exchangeViewerListeners) {
			listener.addRequest(request);
		}

	}

	public Response getResponse() {
		return response;
	}

	public void setResponse(Response res) {

		if (response == res) return; // Setting the current message again changes nothing and must keep its body.
		if (response != null) response.discardBody(); // Drain the previous message body to avoid unread bytes on keep-alive connections.

		response = res;
		if (response != null) {
			response.setErrorMessage(errMessage);
		}

		for (IExchangeViewerListener listener : exchangeViewerListeners) {
			listener.addResponse(res);
		}
	}

	public Proxy getProxy() {
		return proxy;
	}

	public void setProxy(Proxy proxy) {
		this.proxy = proxy;
	}

	public void addExchangeViewerListener(IExchangeViewerListener viewer) {
		exchangeViewerListeners.add(viewer);

	}

	public void removeExchangeViewerListener(IExchangeViewerListener viewer) {
		exchangeViewerListeners.remove(viewer);

	}

	public void addExchangeStoreListener(IExchangesStoreListener viewer) {
		exchangesStoreListeners.add(viewer);
	}

	public void removeExchangeStoreListener(IExchangesStoreListener viewer) {
		exchangesStoreListeners.remove(viewer);
	}

	public void setCompleted() {
		status = COMPLETED;
		notifyExchangeFinished();
	}

	public void setStopped() {
		status = SENT;
		notifyExchangeStopped();
	}

	private void notifyExchangeFinished() {
		for (IExchangeViewerListener listener : exchangeViewerListeners) {
			listener.setExchangeFinished();
		}

		for (IExchangesStoreListener listener : exchangesStoreListeners) {
			listener.setExchangeFinished(this);
		}
	}

	private void notifyExchangeStopped() {
		for (IExchangeViewerListener listener : exchangeViewerListeners) {
			listener.setExchangeStopped();
		}

		for (IExchangesStoreListener listener : exchangesStoreListeners) {
			listener.setExchangeStopped(this);
		}
	}

	public void finishExchange(boolean refresh, String errmsg) {
		errMessage = errmsg;
		if (status != COMPLETED) {
			status = FAILED;
			forceToStop = true;
		}

		if (request != null)
			request.release();
		if (response != null)
			response.release();

		if (refresh) {
			notifyExchangeFinished();
		}
	}

	public void setForceToStop(boolean forceToStop) {
		this.forceToStop = forceToStop;
	}

	public boolean isForcedToStop() {
		return forceToStop;
	}

	public String getErrorMessage() {
		return errMessage;
	}

	public void setErrorMessage(String errMessage) {
		this.errMessage = errMessage;
	}

	public void informExchangeViewerOnRemoval() {
		for (IExchangeViewerListener listener : exchangeViewerListeners) {
			listener.removeExchange();
		}
	}

	public void setReceived() {
		status = RECEIVED;
	}

	/**
	 * @param key Name of the property
	 * @return Value of property or null
	 */
	public Object getProperty(String key) {
        return properties.get(key);
	}

	/**
	 * @param key Name of the property
	 * @param clazz Class of property
	 * @return Value of property or null
	 */
	public <T> T getProperty(String key, Class<T> clazz) {
		Object value = properties.get(key);
		return (clazz.isInstance(value)) ? clazz.cast(value) : null;
	}

	public void setProperty(String key, Object value) {
		properties.put(key, value);
	}

	public long getTimeReqSent() {
		return tReqSent;
	}

	public void setTimeReqSent(long tReqSent) {
		this.tReqSent = tReqSent;
	}

	public long getTimeReqReceived() {
		return tReqReceived;
	}

	public void setTimeReqReceived(long tReqReceived) {
		this.tReqReceived = tReqReceived;
	}

	public void received() {
		setTimeReqReceived(System.currentTimeMillis());
	}

	public long getTimeResSent() {
		return tResSent;
	}

	public void setTimeResSent(long tResSent) {
		this.tResSent = tResSent;
	}

	public long getTimeResReceived() {
		return tResReceived;
	}

	public void setTimeResReceived(long tResReceived) {
		this.tResReceived = tResReceived;
	}

	public String getOriginalRequestUri() {
		return originalRequestUri;
	}

	public void setOriginalRequestUri(String requestUri) {
		this.originalRequestUri = requestUri;
	}

	public String getServer() {
		if (getProxy() instanceof ProxyRule) {
			try {
				if (getRequest().isCONNECTRequest()) {
					return getRequest().getHeader().getHost();
				}

				return new URI(getOriginalRequestUri()).getHost();
			} catch (URISyntaxException e) {
				log.error("", e);
			}
			return getOriginalRequestUri();
		}
		if (getProxy() instanceof AbstractServiceProxy) {
			return ((AbstractServiceProxy) getProxy()).getTargetHost();
		}
		return "";
	}

	/**
	 * @return the destination the request was sent to last, or null if it has not been sent to a backend.
	 */
	public String getUsedDestination() {
		return usedDestination;
	}

	public void setUsedDestination(String usedDestination) {
		this.usedDestination = usedDestination;
	}

	/**
	 * @return the URL the request was sent to. Before it was sent, the first of the
	 *         {@link #getDestinations() destinations} if it is an absolute URL, otherwise the {@link #getServer() server}.
	 *         For a CONNECT request host and port, without a scheme.
	 *         Null if Membrane answered without sending it, or if the destination names no host.
	 */
	public String getTargetUrl() {
		if (usedDestination != null)
			return isAbsoluteUrl(usedDestination) || isConnect() ? usedDestination : null;
		// Answered by Membrane itself, e.g. a cache hit or a rejected request: the destinations were never called.
		if (getResponse() != null)
			return null;
		if (!destinations.isEmpty() && destinations.getFirst() != null && isAbsoluteUrl(destinations.getFirst()))
			return destinations.getFirst();
		return getServer();
	}

	/**
	 * Looks only at the start of the destination: the query of a path can contain a URL, too.
	 */
	private static boolean isAbsoluteUrl(String destination) {
		return getSchemeAndAuthority(destination).contains("://");
	}

	private boolean isConnect() {
		return getRequest() != null && getRequest().isCONNECTRequest();
	}

	/**
	 * @return scheme, host and port of the {@link #getTargetUrl() target URL} without user name and password, e.g.
	 *         "http://node1.example.com:8080", or the target itself if it is not a URL, e.g. a host name.
	 */
	public String getTarget() {
		final var url = getTargetUrl();
		if (url == null)
			return null;
		final var origin = removeUserInfo(getSchemeAndAuthority(url));
		return origin.isEmpty() ? url : origin;
	}

	public long getResponseContentLength() {
		long length = getResponse().getHeader().getContentLength();
		if (length != -1)
			return length;

		if (getResponse().getBody().isRead()) {
			return getResponse().getBody().getLength();
		}

		return -1;
	}

	public long getRequestContentLength() {
		return getRequest().getHeader().getContentLength();
	}

	public String getRequestContentType() {
		return extractContentTypeValue(getRequest().getHeader().getContentType());
	}

	public String getResponseContentType() {
		if (getResponse() == null)
			return "";
		return extractContentTypeValue(getResponse().getHeader().getContentType());
	}

	private String extractContentTypeValue(String contentType) {
		if (contentType == null)
			return "";

		int index = contentType.indexOf(";");
		if (index > 0) {
			return contentType.substring(0, index);
		}
		return contentType;
	}

	public void setDestinations(List<String> destinations) {
		this.destinations = destinations;
	}

	/**
	 * @return Probably never empty.
	 *         Is this guaranteed to always contain at least 1 entry? There are many hardcoded calls with
	 *         getDestinations().get(0) in the system.
	 */
	public List<String> getDestinations() {
		return destinations;
	}

	/**
	 * If &lt;transport reverseDNS="true"/&gt;, getRemoteAddr() returns the hostname of the incoming TCP connection's remote address.
	 * If false, it returns the IP address.
	 */
	public String getRemoteAddr() {
		return remoteAddr;
	}

	public void setRemoteAddr(String remoteAddr) {
		this.remoteAddr = remoteAddr;
	}

	/**
	 * @return The IP address of the incoming TCP connection's remote address.
	 */
	public String getRemoteAddrIp() {
		return remoteAddrIp;
	}

	public void setRemoteAddrIp(String remoteAddrIp) {
		this.remoteAddrIp = remoteAddrIp;
	}

	@Override
	public String toString() {
		return "[time:" + DateFormat.getDateTimeInstance().format(time.getTime()) + (request != null ? ",requestURI:"+ request.getUri() : "") + "]";
	}

	public int getHeapSizeEstimation() {
		if (estimatedHeapSize == -1)
			estimatedHeapSize = estimateHeapSize();
		return estimatedHeapSize;
	}

	public int resetHeapSizeEstimation() {
		int estimatedHeapSize2 = estimatedHeapSize;
		estimatedHeapSize = -1;
		return estimatedHeapSize2;
	}

	protected int estimateHeapSize() {
		return 2600 +
				(nodeStatusTracker != null ? nodeStatusTracker.estimateHeapSize() : 0) +
				(originalRequestUri != null ? originalRequestUri.length() : 0) +
				(request != null ? request.estimateHeapSize() : 0) +
				(response != null ? response.estimateHeapSize() : 0);
	}

	public static <T extends AbstractExchange> T updateCopy(T source, T copy, Runnable bodyUpdatedCallback, BodyCollectingMessageObserver.Strategy strategy, long limit) {
		if (bodyUpdatedCallback != null) {
			if (source.getRequest() != null)
				copy.setRequest(source.getRequest().createSnapshot(bodyUpdatedCallback, strategy, limit));
			if (source.getResponse() != null)
				copy.setResponse(source.getResponse().createSnapshot(bodyUpdatedCallback, strategy, limit));
		}

		copy.setOriginalRequestUri(source.getOriginalRequestUri());
		copy.setTime(source.getTime());
		copy.setErrorMessage(source.getErrorMessage());
		copy.setProxy(source.getProxy());
		copy.setProperties(new HashMap<>(source.getProperties()));
		copy.setStatus(source.getStatus());
		copy.setForceToStop(source.isForcedToStop());
		copy.setTimeReqSent(source.getTimeReqSent());
		copy.setTimeReqReceived(source.getTimeReqReceived());
		copy.setTimeResSent(source.getTimeResSent());
		copy.setTimeResReceived(source.getTimeResReceived());
		copy.setDestinations(new ArrayList<>(source.getDestinations()));
		copy.setUsedDestination(source.getUsedDestination());
		copy.setRemoteAddr(source.getRemoteAddr());
		copy.setRemoteAddrIp(source.getRemoteAddrIp());
		copy.setInterceptorStack(new ArrayList<>(source.getInterceptorStack()));
		copy.setNodeStatusTracker(source.getNodeStatusTracker() == null ? null : source.getNodeStatusTracker().clone());

		return copy;
	}

	/**
	 * Prepares for long-term storage (for example, in-memory {@link ExchangeStore}s).
	 */
	public void detach() {
		properties.clear();
	}

	public abstract long getId();

	public Map<String, Object> getProperties() {
		return properties;
	}

	public void setProperties(Map<String, Object> properties) {
		this.properties = properties;
	}

	public abstract <T extends AbstractExchange> T createSnapshot(Runnable bodyUpdatedCallback, BodyCollectingMessageObserver.Strategy strategy, long limit);

	public ArrayList<Interceptor> getInterceptorStack() {
		return interceptorStack;
	}

	public void setInterceptorStack(ArrayList<Interceptor> interceptorStack){
		this.interceptorStack = interceptorStack;
	}

	/**
	 * Gets the message for the flow.
	 * ADR: The flow is not stored in the Exchange cause it is not a property of the exchange. The flow is a
	 * property of the context where a exchange is used e.g. a plugin in &lt;abort&gt; is executed in the
	 * RESPONSE flow even when outside it happens in an ABORT flow.
	 * @param flow
	 * @return Message
	 */
	public Message getMessage(Flow flow) {
		if (flow.isRequest())
			return request;
		return response; // RESPONSE and ABORT flow both work on the response
	}

	public ExchangeNodeStatusTracker getNodeStatusTracker() {
		return nodeStatusTracker;
	}

	public void setNodeStatusTracker(ExchangeNodeStatusTracker nodeStatusTracker) {
		this.nodeStatusTracker = nodeStatusTracker;
	}

	public void initNodeStatusTracker() {
		this.nodeStatusTracker = new ExchangeNodeStatusTracker(destinations.size());
	}
}
