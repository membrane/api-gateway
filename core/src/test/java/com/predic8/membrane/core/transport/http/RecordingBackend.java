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

package com.predic8.membrane.core.transport.http;

import com.predic8.membrane.core.http.Request;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static java.nio.charset.StandardCharsets.US_ASCII;

/**
 * A backend that answers every request with the same raw response and records the connection each request arrived
 * on, so a test can tell whether a connection was reused. A connection stays open until the client closes it, even
 * after a response that announces <code>close</code>: a client that reuses it anyway sends its next request on it.
 */
final class RecordingBackend implements AutoCloseable {

    private final ServerSocket server;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private final List<Socket> connections = new CopyOnWriteArrayList<>();
    private final List<Integer> connectionNumbers = new CopyOnWriteArrayList<>();

    RecordingBackend(final String response) throws IOException {
        server = new ServerSocket(0);
        executor.submit(() -> accept(response.getBytes(US_ASCII)));
    }

    int getPort() {
        return server.getLocalPort();
    }

    /**
     * For each request received so far, the number of the connection it arrived on, counting from 1.
     */
    List<Integer> getConnectionNumbers() {
        return List.copyOf(connectionNumbers);
    }

    private void accept(final byte[] response) {
        try {
            while (true) {
                final var socket = server.accept();
                connections.add(socket);
                final var number = connections.size();
                executor.submit(() -> answer(socket, number, response));
            }
        } catch (IOException e) {
            // closed
        }
    }

    private void answer(final Socket socket, final int number, final byte[] response) {
        try (socket) {
            final var in = new BufferedInputStream(socket.getInputStream());
            while (true) {
                new Request().read(in, true);
                connectionNumbers.add(number);
                socket.getOutputStream().write(response);
                socket.getOutputStream().flush();
            }
        } catch (Exception e) {
            // the client closed the connection
        }
    }

    @Override
    public void close() throws IOException {
        server.close();
        for (final var connection : connections)
            connection.close();
        executor.shutdownNow();
    }
}
