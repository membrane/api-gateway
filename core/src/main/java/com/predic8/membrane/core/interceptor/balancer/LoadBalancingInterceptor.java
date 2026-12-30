/* Copyright 2009, 2012, 2025 predic8 GmbH, www.predic8.com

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
import com.predic8.membrane.annot.MCChildElement;
import com.predic8.membrane.annot.MCElement;
import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.interceptor.AbstractInterceptor;
import com.predic8.membrane.core.interceptor.Outcome;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;

import static com.predic8.membrane.core.exceptions.ProblemDetails.internal;
import static com.predic8.membrane.core.interceptor.Interceptor.Flow.REQUEST;
import static com.predic8.membrane.core.interceptor.Interceptor.Flow.RESPONSE;
import static com.predic8.membrane.core.interceptor.Outcome.ABORT;
import static com.predic8.membrane.core.interceptor.Outcome.CONTINUE;

/**
 * @description Distributes requests across a set of backend nodes. Nodes are grouped into one or more clusters, and the
 * configured dispatching strategy picks a node for each request, defaulting to round-robin. Failover is always on: the
 * remaining nodes are added as fallback destinations, so a request retries the next node when one fails. When a
 * sessionIdExtractor is configured, requests carrying a known session are pinned to the node that first served it
 * (sticky sessions). On dispatch the chosen node is stored on the exchange and its statistics are updated when the
 * response returns; if no node is available the request is answered with 503. Can only be used inside an api or
 * serviceProxy. See the tutorials under distribution/tutorials/loadbalancing.
 * <pre>
 * balancer:
 *   [ name: &lt;id&gt; ]                  # default: Default
 *   [ sessionIdExtractor: ... ]      # enables sticky sessions
 *   [ roundRobinStrategy | priorityStrategy | byThreadStrategy | faultMonitoringStrategy ]
 *   clusters:                        # 1..*
 *     - name: &lt;id&gt;
 *       nodes:                       # 1..*
 *         - host: &lt;host&gt;
 *           port: &lt;port&gt;
 *     ...
 * </pre>
 * @topic 2. Enterprise Integration Patterns
 * @yaml
 * <pre><code>
 * api:
 *   port: 2000
 *   flow:
 *     - balancer:
 *         name: DemoBalancer
 *         clusters:
 *           - name: PROD
 *             nodes:
 *               - host: node1.predic8.com
 *                 port: 8080
 *               - host: node2.predic8.com
 *                 port: 8090
 * </code></pre>
 */
@MCElement(name = "balancer")
public class LoadBalancingInterceptor extends AbstractInterceptor {

    private static final Logger log = LoggerFactory.getLogger(LoadBalancingInterceptor.class.getName());

    /**
     * Exchange property with the {@link Node} the request was dispatched to.
     */
    static final String DISPATCHED_NODE = "membrane.balancer.dispatchednode";

    /**
     * Round-robin is the default, but it's configurable.
     */
    private DispatchingStrategy strategy = new RoundRobinStrategy();
    private SessionIdExtractor sessionIdExtractor;
    private boolean failOver = true;
    private final Balancer balancer = new Balancer();
    private boolean trackNodeStatus;

    public LoadBalancingInterceptor() {
        name = "balancer";
    }

    @Override
    public void init() {
        super.init();
        strategy.init(router);

        if (sessionIdExtractor != null) {
            sessionIdExtractor.init(router);
        }
    }

    @Override
    public Outcome handleRequest(Exchange exc) {
        Node dispatchedNode;
        try {
            dispatchedNode = getDispatchedNode(exc);
        } catch (EmptyNodeListException e) {
            //This can happen for 2 reasons:
            //1) Initial server misconfiguration. None configured at all.
            //2) All destinations got disabled externally (through Membrane maintenance API). See class EmptyNodeListException.
            String msg = "No backend node found that is ready to handle this request. Check health of backends and balancer configuration.";
            log.error(msg);
            internal(router.getConfiguration().isProduction(), getDisplayName())
                    .status(503)
                    .title("Service unavailable")
                    .addSubSee("node-dispatching")
                    .detail(msg)
                    .buildAndSetResponse(exc);
            return ABORT;
        } catch (Exception e) {
            internal(router.getConfiguration().isProduction(),getDisplayName())
                    .status(503)
                    .title("Service unavailable")
                    .addSubSee("node-dispatching")
                    .detail("Could not get dispatched node!")
                    .exception(e)
                    .buildAndSetResponse(exc);
            return ABORT;
        }

        dispatchedNode.incCounter();
        dispatchedNode.addThread();

        exc.setProperty(DISPATCHED_NODE, dispatchedNode);

        exc.setOriginalRequestUri(dispatchedNode.getDestinationURL(exc));

        exc.getDestinations().clear();
        exc.getDestinations().add(dispatchedNode.getDestinationURL(exc));

        setFailOverNodes(exc, dispatchedNode);

        if (trackNodeStatus)
            exc.initNodeStatusTracker();

        return CONTINUE;
    }


    @Override
    public Outcome handleResponse(Exchange exc) {
        final var node = exc.getProperty(DISPATCHED_NODE, Node.class);
        try {
            try {
                if (sessionIdExtractor != null) {
                    String sessionId;
                    try {
                        sessionId = sessionIdExtractor.getSessionId(exc, RESPONSE);
                    } catch (Exception e) {
                        internal(router.getConfiguration().isProduction(),getDisplayName())
                                .addSubSee("sessionid-extraction")
                                .detail("Could not get session id!")
                                .exception(e)
                                .buildAndSetResponse(exc);
                        return ABORT;
                    }

                    if (sessionId != null) {
                        balancer.addSession2Cluster(sessionId, BalancerUtil.getSingleClusterNameOrDefault(balancer), node);
                    }
                }
            } finally {
                // Before the statistics are updated, because Node.getLost() would subtract the request twice otherwise.
                node.removeThread();
            }

            updateDispatchedNode(exc);

            return CONTINUE;
        } finally {
            // Both finally blocks also run if this aborts or fails, because handleAbort is not called then.
            strategy.done(exc);
        }
    }

    @Override
    public void handleAbort(Exchange exc) {
        // The request leaves the balancer without a response, so release its slot here.
        // There may be no dispatched node; the strategy tolerates that.
        strategy.done(exc);

        final var node = exc.getProperty(DISPATCHED_NODE, Node.class);
        if (node != null) // null if the request never reached this balancer
            node.removeThread();
    }

    /**
     * Add secondary destinations in case the primary fails.
     */
    private void setFailOverNodes(Exchange exc, Node dispatchedNode) {
        if (!failOver)
            return;

        for (Node ep : getEndpoints()) {
            if (!ep.equals(dispatchedNode)) { //don't add the primary one again
                exc.getDestinations().add(ep.getDestinationURL(exc));
            }
        }
    }

    private void updateDispatchedNode(Exchange exc) {
        Node n = exc.getProperty(DISPATCHED_NODE, Node.class);
        // exc.timeResSent will be overridden later as exc really
        // completes, but to collect the statistics we use the current time
        exc.setTimeResSent(System.currentTimeMillis());
        n.collectStatisticsFrom(exc);
    }

    private Node getDispatchedNode(Exchange exc) throws Exception {
        String sessionId;
        if (sessionIdExtractor == null
            || (sessionId = sessionIdExtractor.getSessionId(exc, REQUEST)) == null) {
            log.debug("no session id found.");
            return strategy.dispatch(this, exc);
        }

        Session s = getSession(sessionId);
        if (s == null)
            log.debug("no session found for id {}", sessionId);
        if (s == null || !s.getNode().canServeExistingSessions()) {
            log.debug("assigning new node for session id {}", sessionId
                                                              + (s != null ? " (old node was " + s.getNode() + ")" : ""));
            balancer.addSession2Cluster(sessionId, BalancerUtil.getSingleClusterNameOrDefault(balancer), strategy.dispatch(this, exc));
        }
        s = getSession(sessionId);
        s.used();
        return s.getNode();
    }

    private Session getSession(String sessionId) {
        return balancer.getSessions(BalancerUtil.getSingleClusterNameOrDefault(balancer)).get(sessionId);
    }

    /**
     * @description Identifies this balancer when more than one is configured. Used by the web administration
     * interface and the lbclient to address its nodes.
     * @example balancer1
     * @default Default
     */
    @MCAttribute
    public void setName(String name) {
        balancer.setName(name);
    }


    /**
     * This is *NOT* {@link #getDisplayName()}, but the balancer's name set in
     * the proxy configuration to identify this balancer.
     */
    public String getName() {
        return balancer.getName();
    }

    public DispatchingStrategy getDispatchingStrategy() {
        return strategy;
    }

    /**
     * @description Strategy that picks a node for each request. Defaults to round-robin when omitted.
     */
    @MCChildElement(order = 3)
    public void setDispatchingStrategy(DispatchingStrategy strategy) {
        this.strategy = strategy;
    }

    public List<Node> getEndpoints() {
        return balancer.getAvailableNodesByCluster(BalancerUtil.getSingleClusterNameOrDefault(balancer)); // fallback
    }

    public SessionIdExtractor getSessionIdExtractor() {
        return sessionIdExtractor;
    }

    /**
     * @description Extracts a session ID from requests and responses to enable sticky sessions. Requests carrying a
     * known session are routed back to the node that first handled it, until that node goes down.
     */
    @MCChildElement(order = 1)
    public void setSessionIdExtractor(
            SessionIdExtractor sessionIdExtractor) {
        this.sessionIdExtractor = sessionIdExtractor;
    }

    public boolean isFailOver() {
        return failOver;
    }

    public void setFailOver(boolean failOver) {
        this.failOver = failOver;
    }

    public Balancer getClusterManager() {
        return balancer;
    }

    /**
     * @description Clusters of nodes managed by this balancer. Nodes in the same cluster share session state.
     */
    @MCChildElement(order = 2)
    public void setClusters(List<Cluster> clusters) {
        this.balancer.setClusters(clusters);
    }

    public List<Cluster> getClusters() {
        return balancer.getClusters();
    }

    public long getSessionTimeout() {
        return balancer.getSessionTimeout();
    }

    /**
     * @description Time in milliseconds after which an idle sticky session expires. Applies only when a
     * sessionIdExtractor is configured. <code>0</code> disables expiry.
     * @example 600000
     * @default 3600000
     */
    @MCAttribute
    public void setSessionTimeout(long sessionTimeout) {
        balancer.setSessionTimeout(sessionTimeout);
    }

    @Override
    public String getShortDescription() {
        return "Performs load-balancing between <a href=\"/admin/balancers\">several nodes</a>.";
    }

    public boolean isTrackNodeStatus() {
        return trackNodeStatus;
    }

    /**
     * @description Whether to record the per-node outcome of every request on the exchange, so later plugins can
     * inspect which node handled it and how.
     * @default false
     */
    @MCAttribute
    public void setTrackNodeStatus(boolean trackNodeStatus) {
        this.trackNodeStatus = trackNodeStatus;
    }
}
