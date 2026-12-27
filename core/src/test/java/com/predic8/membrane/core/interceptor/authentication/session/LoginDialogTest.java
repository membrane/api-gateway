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

package com.predic8.membrane.core.interceptor.authentication.session;

import com.predic8.membrane.core.router.DummyTestRouter;
import com.predic8.membrane.core.util.ConfigurationException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static com.predic8.membrane.core.http.Request.get;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;

class LoginDialogTest {

    /**
     * The startup check for {@code index.html} and the files the dialog serves name the same directory, the one the
     * file resolver opens for the combined location. Each case has a directory of its own, so that a check that
     * looks in the wrong directory cannot find another case's {@code index.html}.
     */
    @Test
    void dialogDirectoryIsCheckedAndServedAlike(@TempDir Path dir) throws Exception {
        final var cases = Map.of(
                "login+pages", "login+pages",
                "login%2Dpages", "login-pages",
                "login pages", "login pages");
        final var executables = new ArrayList<Executable>();
        var n = 0;
        for (final var entry : cases.entrySet()) {
            final var configDir = Files.createDirectory(dir.resolve("case" + n++));
            writeDialog(configDir.resolve(entry.getValue()));
            final var config = configDir.resolve("apis.yaml");
            for (final var base : List.of(config.toString(), config.toUri().toString()))
                executables.add(() -> assertEquals("style", getStyle(initDialog(entry.getKey(), base)), base + " " + entry.getKey()));
        }
        assertAll(executables);
    }

    /**
     * "conf%41" must not be read as "confA", which exists as well and has a dialog of its own.
     */
    @ParameterizedTest
    @ValueSource(strings = {"100%", "conf%41"})
    void dialogInDirectoryWithPercentIsServed(String name, @TempDir Path dir) throws Exception {
        final var configDir = Files.createDirectory(dir.resolve(name));
        writeDialog(configDir.resolve("login"));
        final var otherDialog = Files.createDirectory(dir.resolve("confA")).resolve("login");
        writeDialog(otherDialog);
        Files.writeString(otherDialog.resolve("style.css"), "other");
        final var config = configDir.resolve("apis.yaml");

        assertAll(Stream.of(config.toString().replace("%", "%25"), config.toUri().toString())
                .map(base -> () -> assertEquals("style", getStyle(initDialog("login", base)), base)));
    }

    @Test
    void missingIndexIsAConfigurationError(@TempDir Path dir) throws Exception {
        Files.createDirectory(dir.resolve("login"));

        assertThrows(ConfigurationException.class, () -> initDialog("login", dir.resolve("apis.yaml").toString()));
    }

    /**
     * The dialog strips its own path and passes the rest to its web server before anyone has logged in, so a
     * path that turns absolute must not reach a file outside the dialog directory.
     */
    @Test
    void leadingSlashPathStaysInDialogDirectory(@TempDir Path dir) throws Exception {
        final var configDir = Files.createDirectory(dir.resolve("config"));
        writeDialog(configDir.resolve("login"));
        final var secret = Files.writeString(dir.resolve("secret.txt"), "secret");
        final var dialog = initDialog("login", configDir.resolve("apis.yaml").toString());

        final var relative = secret.toUri().getRawPath().substring(1);
        for (final var path : List.of("/login/%2F" + relative, "/login/%2F%2F" + relative, "/login/%5C" + relative,
                "/login/%2Flog4j2.xml")) {
            final var exc = get(path).buildExchange();
            dialog.handleLoginRequest(exc);
            assertEquals(400, exc.getResponse().getStatusCode(), path);
        }
    }

    private static void writeDialog(Path dir) throws Exception {
        Files.createDirectory(dir);
        Files.writeString(dir.resolve("index.html"), "<html></html>");
        Files.writeString(dir.resolve("style.css"), "style");
    }

    private static LoginDialog initDialog(String location, String baseLocation) {
        final var dialog = new LoginDialog(null, null, mock(SessionManager.class), null, location, baseLocation, "", "/login/", false, null);
        dialog.init(new DummyTestRouter());
        return dialog;
    }

    private static String getStyle(LoginDialog dialog) throws Exception {
        final var exc = get("/login/style.css").buildExchange();
        dialog.handleLoginRequest(exc);
        assertEquals(200, exc.getResponse().getStatusCode(), exc.getResponse().getBodyAsStringDecoded());
        return exc.getResponse().getBodyAsStringDecoded();
    }
}
