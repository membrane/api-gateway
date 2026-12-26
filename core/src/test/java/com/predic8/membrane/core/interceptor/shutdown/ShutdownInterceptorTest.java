/* Copyright 2026 predic8 GmbH, www.predic8.com

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

   http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License. */
package com.predic8.membrane.core.interceptor.shutdown;

import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.router.Router;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;

import static com.predic8.membrane.core.http.Header.*;
import static com.predic8.membrane.core.http.Request.get;
import static com.predic8.membrane.core.http.Request.post;
import static com.predic8.membrane.core.interceptor.Outcome.RETURN;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ShutdownInterceptorTest {

    private Router router;
    private ShutdownInterceptor interceptor;

    @BeforeEach
    void setUp() {
        router = mock(Router.class, RETURNS_DEEP_STUBS);
        when(router.isRunning()).thenReturn(true);
        interceptor = new ShutdownInterceptor();
        interceptor.init(router);
    }

    @Test
    void postStartsShutdown() throws Exception {
        final var exc = post("/shutdown").buildExchange();

        assertEquals(RETURN, interceptor.handleRequest(exc));

        assertEquals(202, exc.getResponse().getStatusCode());
        verify(router, timeout(5000)).stop();
    }

    @Test
    void getIsRejected() throws Exception {
        final var exc = get("/shutdown").buildExchange();

        assertEquals(RETURN, interceptor.handleRequest(exc));

        assertEquals(405, exc.getResponse().getStatusCode());
        assertEquals("POST", exc.getResponse().getHeader().getFirstValue(ALLOW));
        assertNoStop();
    }

    @Test
    void crossSiteRequestIsRejected() throws Exception {
        final var exc = post("/shutdown").header(SEC_FETCH_SITE, "cross-site").buildExchange();

        assertEquals(RETURN, interceptor.handleRequest(exc));

        assertEquals(403, exc.getResponse().getStatusCode());
        assertNoStop();
    }

    @Test
    void foreignOriginIsRejected() throws Exception {
        final var exc = post("http://localhost:2000/shutdown")
                .header(HOST, "localhost:2000")
                .header(ORIGIN, "https://attacker.example.com")
                .buildExchange();

        assertEquals(RETURN, interceptor.handleRequest(exc));

        assertEquals(403, exc.getResponse().getStatusCode());
        assertNoStop();
    }

    @Test
    void routerNotRunning() throws Exception {
        when(router.isRunning()).thenReturn(false);
        final var exc = post("/shutdown").buildExchange();

        assertEquals(RETURN, interceptor.handleRequest(exc));

        assertEquals(503, exc.getResponse().getStatusCode());
        assertNoStop();
    }

    @Test
    void notRunningReleasesTrigger() throws Exception {
        when(router.isRunning()).thenReturn(false, true);

        assertEquals(503, handle(post("/shutdown").buildExchange()));
        assertEquals(202, handle(post("/shutdown").buildExchange()));
        verify(router, timeout(5000)).stop();
    }

    @Test
    void secondRequestDoesNotStopAgain() throws Exception {
        final var stopEntered = new CountDownLatch(1);
        final var releaseStop = new CountDownLatch(1);
        doAnswer(invocation -> {
            stopEntered.countDown();
            releaseStop.await(5, SECONDS);
            return null;
        }).when(router).stop();

        try {
            assertEquals(202, handle(post("/shutdown").buildExchange()));
            assertTrue(stopEntered.await(5, SECONDS));

            // The first stop is still running: the second request must not start another one.
            assertEquals(503, handle(post("/shutdown").buildExchange()));
        } finally {
            releaseStop.countDown();
        }
        verify(router, times(1)).stop();
    }

    @Test
    void failedStopAllowsRetry() throws Exception {
        doThrow(new IllegalStateException("simulated stop failure")).doNothing().when(router).stop();
        assertRetryAfterFailedStop();
    }

    @Test
    void errorFromStopAllowsRetry() throws Exception {
        doThrow(new NoClassDefFoundError("simulated stop failure")).doNothing().when(router).stop();
        assertRetryAfterFailedStop();
    }

    private void assertRetryAfterFailedStop() throws Exception {
        assertEquals(202, handle(post("/shutdown").buildExchange()));
        verify(router, timeout(5000)).stop();

        // The flag is released only after stop() has failed, so a retry may still see 503 for a moment.
        final var deadline = System.currentTimeMillis() + 5000;
        var status = handle(post("/shutdown").buildExchange());
        while (status != 202 && System.currentTimeMillis() < deadline) {
            Thread.sleep(20);
            status = handle(post("/shutdown").buildExchange());
        }

        assertEquals(202, status);
        verify(router, timeout(5000).times(2)).stop();
    }

    private int handle(Exchange exc) {
        interceptor.handleRequest(exc);
        return exc.getResponse().getStatusCode();
    }

    private void assertNoStop() throws InterruptedException {
        Thread.sleep(300); // longer than the delay before the router is stopped
        verify(router, never()).stop();
    }
}
