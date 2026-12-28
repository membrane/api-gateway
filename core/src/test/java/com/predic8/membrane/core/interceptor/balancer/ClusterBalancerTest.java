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
package com.predic8.membrane.core.interceptor.balancer;

import com.predic8.membrane.core.exchange.*;
import com.predic8.membrane.core.http.*;
import com.predic8.membrane.core.proxies.*;
import com.predic8.membrane.core.router.*;
import org.junit.jupiter.api.*;

import java.io.*;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static com.predic8.membrane.core.http.MimeType.*;
import static com.predic8.membrane.core.http.Response.*;
import static com.predic8.membrane.core.interceptor.Outcome.ABORT;
import static com.predic8.membrane.core.interceptor.Outcome.CONTINUE;
import static com.predic8.membrane.core.interceptor.balancer.LoadBalancingInterceptor.DISPATCHED_NODE;
import static com.predic8.membrane.core.interceptor.balancer.Node.Status.*;
import static com.predic8.membrane.test.TestUtil.*;
import static org.junit.jupiter.api.Assertions.*;

public class ClusterBalancerTest {

    private static XMLElementSessionIdExtractor extractor;
    private static LoadBalancingInterceptor lb;
    private static Router r;

    @BeforeAll
    static void setUp() throws Exception {

        extractor = new XMLElementSessionIdExtractor();
        extractor.setLocalName("session");
        extractor.setNamespace("http://predic8.com/session/");

        r = new DummyTestRouter();

        lb = new LoadBalancingInterceptor();
        lb.setSessionIdExtractor(extractor);
        lb.setName("Default");

        ServiceProxy sp = new ServiceProxy(new ServiceProxyKey(3011), "predic8.com", 80);
        sp.getFlow().add(lb);
        r.add(sp);
        r.init();

        BalancerUtil.up(r, "Default", "Default", "localhost", 2000);
        BalancerUtil.up(r, "Default", "Default", "localhost", 3000);
    }

    @AfterAll
    static void tearDown() {
        r.stop();
    }

    @Test
    void clusterBalancerRequest() throws Exception {
        Exchange exc = getExchangeWithSession();

        lb.handleRequest(exc);

        Session s = BalancerUtil.getSessions(r, "Default", "Default").get("555555");
        assertEquals("localhost", s.getNode().getHost());

        assertEquals(2, exc.getDestinations().size());

        String stickyDestination = exc.getDestinations().getFirst();
        lb.handleRequest(exc);

        assertEquals(1, BalancerUtil.getSessions(r, "Default", "Default").size());
        assertEquals(stickyDestination, exc.getDestinations().getFirst());

        BalancerUtil.takeout(r, "Default", "Default", "localhost", s.getNode().getPort());
        assertEquals(1, BalancerUtil.getAvailableNodesByCluster(r, "Default", "Default").size());
        assertNotEquals(stickyDestination, BalancerUtil.getAvailableNodesByCluster(r, "Default", "Default").getFirst());

        lb.handleRequest(exc);
        assertEquals(stickyDestination, exc.getDestinations().getFirst());

        BalancerUtil.down(r, "Default", "Default", "localhost", s.getNode().getPort());
        lb.handleRequest(exc);

        assertNotEquals(stickyDestination, exc.getDestinations().getFirst());
    }

    @Test
    public void testClusterBalancerNoSessionRequestResponse() throws Exception {
        Exchange exc = getExchangeWithOutSession();

        lb.handleRequest(exc);
        assertNull(BalancerUtil.getSessions(r, "Default", "Default").get("444444"));

        Node stickyNode = (Node) exc.getProperty(DISPATCHED_NODE);
        assertNotNull(stickyNode);

        exc.setResponse(getResponse());

        lb.handleResponse(exc);

        assertEquals(stickyNode, BalancerUtil.getSessions(r, "Default", "Default").get("444444").getNode());

    }

    @Test
    void sessionLeavesTakenOutNodeOnlyWhenItsHealthCheckFails() throws Exception {
        final var node1 = new Node("localhost", 2000);
        final var node2 = new Node("localhost", 3000);
        final var cluster = new Cluster();
        cluster.setNodes(List.of(node1, node2));
        final var balancer = new LoadBalancingInterceptor();
        balancer.setSessionIdExtractor(extractor);
        balancer.setClusters(List.of(cluster));

        final var sticky = dispatchSession(balancer);
        final var other = sticky == node1 ? node2 : node1;

        sticky.setStatus(TAKEOUT);
        sticky.reportHealth(UP);
        assertSame(sticky, dispatchSession(balancer));

        sticky.reportHealth(DOWN);
        sticky.setStatus(TAKEOUT); // e.g. a repeated cluster notification, says nothing about the health
        assertTrue(sticky.isTakeOut());
        assertSame(other, dispatchSession(balancer));

        sticky.reportHealth(UP);
        assertTrue(sticky.isTakeOut());
        assertSame(other, dispatchSession(balancer), "the session must not move back");
    }

    @Test
    void abortedRequestIsNoLongerInFlight() throws Exception {
        final var node = new Node("localhost", 2000);
        final var balancer = balancerWith(node);
        final var exc = getExchangeWithOutSession();

        assertEquals(CONTINUE, balancer.handleRequest(exc));
        assertEquals(1, node.getThreads());

        balancer.handleAbort(exc);
        assertEquals(0, node.getThreads());
        assertEquals(1, node.getLost());
    }

    @Test
    void abortWithoutDispatchedNode() throws Exception {
        final var node = new Node("localhost", 2000);

        balancerWith(node).handleAbort(getExchangeWithOutSession());
        assertEquals(0, node.getThreads());
    }

    @Test
    void requestIsNoLongerInFlightWhenSessionExtractionFromResponseFails() throws Exception {
        final var node = new Node("localhost", 2000);
        final var balancer = balancerWith(node);
        balancer.init(r);
        balancer.setSessionIdExtractor((exchange, flow) -> {
            if (flow.isResponse())
                throw new IOException("unreadable response");
            return null;
        });
        final var exc = getExchangeWithOutSession();

        assertEquals(CONTINUE, balancer.handleRequest(exc));
        exc.setResponse(getResponse());
        assertEquals(ABORT, balancer.handleResponse(exc));
        assertEquals(0, node.getThreads());
    }

    @Test
    void requestIsInFlightWhileSessionIdIsExtractedFromResponse() throws Exception {
        final var node = new Node("localhost", 2000);
        final var threadsDuringExtraction = new AtomicInteger();
        final var balancer = balancerWith(node);
        balancer.init(r);
        balancer.setSessionIdExtractor((exchange, flow) -> {
            if (flow.isResponse())
                threadsDuringExtraction.set(node.getThreads());
            return null;
        });
        final var exc = getExchangeWithOutSession();

        assertEquals(CONTINUE, balancer.handleRequest(exc));
        exc.setResponse(getResponse());
        assertEquals(CONTINUE, balancer.handleResponse(exc));
        assertEquals(1, threadsDuringExtraction.get());
        assertEquals(0, node.getThreads());
    }

    @Test
    void answeredRequestIsNotSubtractedTwiceFromLost() throws Exception {
        final var lostAfterStatistics = new AtomicInteger();
        final var node = new Node("localhost", 2000) {
            @Override
            public void collectStatisticsFrom(Exchange exc) {
                super.collectStatisticsFrom(exc);
                lostAfterStatistics.set(getLost());
            }
        };
        final var balancer = balancerWith(node);
        final var exc = getExchangeWithOutSession();

        assertEquals(CONTINUE, balancer.handleRequest(exc));
        exc.setResponse(getResponse());
        assertEquals(CONTINUE, balancer.handleResponse(exc));
        assertEquals(0, lostAfterStatistics.get());
        assertEquals(0, node.getLost());
    }

    private static LoadBalancingInterceptor balancerWith(Node node) {
        final var cluster = new Cluster();
        cluster.setNodes(List.of(node));
        final var balancer = new LoadBalancingInterceptor();
        balancer.setClusters(List.of(cluster));
        return balancer;
    }

    private Node dispatchSession(LoadBalancingInterceptor balancer) throws IOException {
        final var exc = getExchangeWithSession();
        assertEquals(CONTINUE, balancer.handleRequest(exc));
        return exc.getProperty(DISPATCHED_NODE, Node.class);
    }

    @Test
    void noNodeFound() throws Exception {
        Exchange exc = getExchangeWithOutSession();

        BalancerUtil.down(r, "Default", "Default", "localhost", 2000);
        BalancerUtil.down(r, "Default", "Default", "localhost", 3000);

        lb.handleRequest(exc);
        assertEquals(503, exc.getResponse().getStatusCode());
    }

    private Response getResponse() throws IOException {
        Response res = ok().build();
        res.setHeader(getHeader());
        res.setBodyContent(readResource("/getBankResponsewithSession.xml"));
        return res;
    }

    private Exchange getExchangeWithSession() throws IOException {
        Exchange exc = new Exchange(null);
        Request res = new Request();
        res.setHeader(getHeader());
        res.setBodyContent(readResource("/getBankwithSession555555.xml"));
        exc.setRequest(res);
        exc.setOriginalRequestUri("/axis2/services/BLZService");
        return exc;
    }

    private Exchange getExchangeWithOutSession() throws IOException {
        Exchange exc = new Exchange(null);
        Request res = new Request();
        res.setHeader(getHeader());
        res.setBodyContent(readResource("/getBank.xml"));
        exc.setRequest(res);
        exc.setOriginalRequestUri("/axis2/services/BLZService");
        return exc;
    }

    private Header getHeader() {
        Header h = new Header();
        h.setContentType(APPLICATION_SOAP_XML);
        return h;
    }

}
