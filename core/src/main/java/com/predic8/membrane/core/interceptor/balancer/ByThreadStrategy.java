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
package com.predic8.membrane.core.interceptor.balancer;

import com.predic8.membrane.annot.MCAttribute;
import com.predic8.membrane.annot.MCElement;
import com.predic8.membrane.core.config.AbstractXmlElement;
import com.predic8.membrane.core.exchange.AbstractExchange;
import com.predic8.membrane.core.router.Router;

import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import javax.xml.stream.XMLStreamWriter;
import java.util.Hashtable;
import java.util.Map;

import static com.predic8.membrane.core.interceptor.balancer.LoadBalancingInterceptor.DISPATCHED_NODE;

/**
 * @description Dispatches each request to a node that has fewer than maxNumberOfThreadsPerEndpoint requests in flight,
 * capping concurrency per node. When every node is at capacity it waits retryTimeOnBusy milliseconds and retries, up to
 * five times, then fails the request with an error.
 * @yaml <pre><code>
 * balancer:
 *   byThreadStrategy:
 *     maxNumberOfThreadsPerEndpoint: 10
 *   clusters:
 *     - nodes:
 *         - host: node1.predic8.com
 *           port: 8080
 * </code></pre>
 */
@MCElement(name="byThreadStrategy")
public class ByThreadStrategy extends AbstractXmlElement implements DispatchingStrategy {

	private int maxNumberOfThreadsPerEndpoint = 5;

	private final Map<String, Integer> endpointCount = new Hashtable<>();

	private int retryTimeOnBusy = 1000;

	public void done(AbstractExchange exc) {
		Node node = exc.getProperty(DISPATCHED_NODE, Node.class);
		if (node == null)
			return;
		String endPoint = getHostColonPort(node);
		if (endpointCount.containsKey(endPoint)) {
			Integer counter = endpointCount.get(endPoint);
			counter--;
			if (counter == 0) {
				endpointCount.remove(endPoint);
			} else {
				endpointCount.put(endPoint, counter);
			}
		}
	}

	public Node dispatch(LoadBalancingInterceptor interceptor, AbstractExchange exc) {
		for (int j = 0; j < 5; j++) {
			for (Node ep : interceptor.getEndpoints()) {
				String hostColonPort = getHostColonPort(ep);
				if (!endpointCount.containsKey(hostColonPort)) {
					endpointCount.put(hostColonPort, 1);
					return ep;
				}

				Integer counter = endpointCount.get(hostColonPort);
				if (counter < maxNumberOfThreadsPerEndpoint) {
					counter++;
					endpointCount.put(hostColonPort, counter);
					return ep;
				} else {
                }

			}
			try {
				Thread.sleep(retryTimeOnBusy);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		}

		throw new RuntimeException("All available servers are busy.");
	}

	/**
	 * @description Maximum number of requests allowed in flight per node at the same time.
	 * @default 5
	 */
	@MCAttribute
	public void setMaxNumberOfThreadsPerEndpoint(int maxNumberOfThreadsPerEndpoint) {
		this.maxNumberOfThreadsPerEndpoint = maxNumberOfThreadsPerEndpoint;
	}

	/**
	 * @description Time in milliseconds to wait before retrying when all nodes are at capacity.
	 * @default 1000
	 */
	@MCAttribute
	public void setRetryTimeOnBusy(int retryTimeOnBusy) {
		this.retryTimeOnBusy = retryTimeOnBusy;
	}

	public int getMaxNumberOfThreadsPerEndpoint() {
		return maxNumberOfThreadsPerEndpoint;
	}

	public int getRetryTimeOnBusy() {
		return retryTimeOnBusy;
	}

	private String getHostColonPort(Node ep) {
		return ep.getHost()+":"+ep.getPort();
	}

	@Override
	public void write(XMLStreamWriter out)
			throws XMLStreamException {

		out.writeStartElement("byThreadStrategy");

		out.writeAttribute("retryTimeOnBusy", ""+retryTimeOnBusy);
		out.writeAttribute("maxNumberOfThreadsPerEndpoint", ""+maxNumberOfThreadsPerEndpoint);

		out.writeEndElement();
	}

	@Override
	protected void parseAttributes(XMLStreamReader token) {
		retryTimeOnBusy = Integer.parseInt(token.getAttributeValue("", "retryTimeOnBusy"));
		maxNumberOfThreadsPerEndpoint = Integer.parseInt(token.getAttributeValue("", "maxNumberOfThreadsPerEndpoint"));
	}

	@Override
	protected String getElementName() {
		return "byThreadStrategy";
	}

	@Override
	public void init(Router router) {
		// do nothing
	}
}
