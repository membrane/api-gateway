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

package com.predic8.membrane.tutorials.extending_membrane;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;

import static io.restassured.RestAssured.given;
import static java.lang.System.nanoTime;
import static java.lang.Thread.sleep;
import static java.net.InetAddress.getLoopbackAddress;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertEquals;

class HealthCheckInterceptorTutorialTest extends AbstractExtendingMembraneTutorialTest {

    @Override
    protected String getTutorialYaml() {
        return "13-Health-Check-Interceptor.yaml";
    }

    /**
     * Uses a local backend, because the test has to start and stop it.
     */
    @Override
    protected void startMembrane() throws Exception {
        replaceInFile2(getTutorialYaml(), "https://api.predic8.de", "http://localhost:2001");
        super.startMembrane();
    }

    @Test
    void followsTheStateOfTheBackend() throws Exception {
        waitForStatus(503);

        final var backend = startBackend();
        try {
            waitForStatus(200);
        } finally {
            backend.stop(0);
        }

        waitForStatus(503);
    }

    private static HttpServer startBackend() throws Exception {
        final var server = HttpServer.create(new InetSocketAddress(getLoopbackAddress(), 2001), 0);
        server.createContext("/", exchange -> {
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        server.start();
        return server;
    }

    /**
     * The interceptor notices a change with the next check. Until then the status can be another one.
     */
    private static void waitForStatus(int expected) throws InterruptedException {
        final var deadline = nanoTime() + SECONDS.toNanos(15);
        var actual = getStatus();
        while (actual != expected && nanoTime() < deadline) {
            sleep(200);
            actual = getStatus();
        }
        assertEquals(expected, actual);
    }

    private static int getStatus() {
        return given().when().get(LOCALHOST_2000).statusCode();
    }
}
