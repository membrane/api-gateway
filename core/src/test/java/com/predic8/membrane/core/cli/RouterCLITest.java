/* Copyright 2023 predic8 GmbH, www.predic8.com

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

   http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License. */

package com.predic8.membrane.core.cli;

import com.predic8.membrane.annot.yaml.ConfigurationParsingException;
import com.predic8.membrane.annot.yaml.YamlSyntaxException;
import com.predic8.membrane.core.openapi.serviceproxy.APIProxy;
import com.predic8.membrane.core.resolver.ResolverMap;
import com.predic8.membrane.core.router.DefaultRouter;
import com.predic8.membrane.core.router.Router;
import com.predic8.membrane.core.router.YamlRouterBootstrap;
import com.predic8.membrane.test.TestAppender;
import org.apache.commons.cli.ParseException;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.stream.Stream;

import static com.predic8.membrane.annot.yaml.spel.PropsPropertyAccessor.setProperties;
import static com.predic8.membrane.core.util.NetworkTestUtil.freePort;
import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static java.nio.file.attribute.PosixFilePermissions.fromString;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.condition.OS.WINDOWS;

class RouterCLITest {

    @Test
    void getUserDir() {
        assertTrue(RouterCLI.getUserDir().endsWith("/"));
    }

    /**
     * Dry run (-t) on a YAML configuration must parse it as YAML instead of feeding it to the XML
     * parser (which failed with "Content is not allowed in prolog", see issue #3104).
     */
    @Test
    void verifyYamlConfiguration() {
        assertDoesNotThrow(() ->
                RouterCLI.verifyConfiguration("src/test/resources/configuration/dry-run.apis.yaml"));
    }

    @Test
    void yamlSyntaxErrorIsDescribedOnceWithTheOffendingLines(@TempDir Path dir) throws Exception {
        final var config = Files.writeString(dir.resolve("apis.yaml"), """
                api:
                  port: 2000
                -
                """);
        final var e = assertThrows(YamlSyntaxException.class, () -> RouterCLI.verifyConfiguration(config.toString()));
        final var description = RouterCLI.describeConfigurationParsingError(e);
        assertTrue(description.contains("> 3 | -"), description);
        assertFalse(description.contains("in 'reader'"), description);
    }

    /**
     * "Could not read included file" alone does not say why: the reason is only in the cause.
     */
    @Test
    void configurationErrorShowsReasonFromCause(@TempDir Path dir) throws Exception {
        Files.write(dir.resolve("latin1.apis.yaml"), "api:\n  description: café\n".getBytes(ISO_8859_1));
        final var config = Files.writeString(dir.resolve("apis.yaml"), """
                include:
                  - latin1.apis.yaml
                """);
        final var e = assertThrows(ConfigurationParsingException.class, () -> RouterCLI.verifyConfiguration(config.toString()));
        final var description = RouterCLI.describeConfigurationParsingError(e);
        assertTrue(description.contains("Root cause: MalformedInputException"), description);
    }

    /**
     * The message of an AccessDeniedException is only the path, which the message already names:
     * the type is the reason.
     */
    @Test
    @DisabledOnOs(WINDOWS)
    void configurationErrorShowsTypeOfCauseThatOnlyNamesTheFile(@TempDir Path dir) throws Exception {
        final var unreadable = Files.writeString(dir.resolve("unreadable.apis.yaml"), "api:\n  port: 2000\n");
        Files.setPosixFilePermissions(unreadable, fromString("---------"));
        assumeFalse(Files.isReadable(unreadable), "running as root");
        final var config = Files.writeString(dir.resolve("apis.yaml"), """
                include:
                  - unreadable.apis.yaml
                """);
        final var e = assertThrows(ConfigurationParsingException.class, () -> RouterCLI.verifyConfiguration(config.toString()));
        final var description = RouterCLI.describeConfigurationParsingError(e);
        assertTrue(description.contains("Root cause: AccessDeniedException"), description);
    }

    @Test
    void configurationErrorOmitsCauseThatRepeatsTheMessage() {
        final var e = new ConfigurationParsingException("Invalid value: boom", new IllegalArgumentException("boom"), null);
        assertFalse(RouterCLI.describeConfigurationParsingError(e).contains("Root cause"));
    }

    /**
     * <code>oas -l ""</code> passes commons-cli's required check (it only guarantees presence) and
     * used to end in a message-less RuntimeException, see issue #3224.
     */
    @Test
    void getLocationRejectsEmptyLocation() throws ParseException {
        MembraneCommandLine cl = new MembraneCommandLine();
        cl.parse(new String[]{"oas", "-l", ""});

        assertEquals("Invalid value for -l: the OpenAPI location must not be empty.",
                assertThrows(InvalidOptionValueException.class, () -> RouterCLI.getLocation(cl)).getMessage());
    }

    /**
     * The configuration loaders decode the location, so "conf%41" was read as "confA".
     */
    @ParameterizedTest
    @ValueSource(strings = {"100%", "conf%41", "a b", "a+b"})
    void configurationInWorkingDirectoryIsFound(String name, @TempDir Path dir) throws Exception {
        final var workingDirectory = Files.createDirectory(dir.resolve(name));
        Files.copy(Path.of("src/test/resources/configuration/dry-run.apis.yaml"), workingDirectory.resolve("apis.yaml"));
        Files.copy(Path.of("src/test/resources/proxies.xml"), workingDirectory.resolve("proxies.xml"));

        assertAll(Stream.of(new String[]{"-c", "apis.yaml"}, new String[]{"-c", "proxies.xml"}, new String[]{"-t", "apis.yaml"})
                .map(args -> () -> assertDoesNotThrow(() -> verifyInWorkingDirectory(workingDirectory, args), String.join(" ", args))));
        // Without an option
        assertAll(Stream.of("apis.yaml", "proxies.xml")
                .map(file -> () -> assertDoesNotThrow(() -> RouterCLI.verifyConfiguration(RouterCLI.tryConfig(workingDirectory.toString(), file)), file)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"100%", "conf%41", "a b", "a+b"})
    void openApiInWorkingDirectoryIsFound(String name, @TempDir Path dir) throws Exception {
        final var workingDirectory = Files.createDirectory(dir.resolve(name));
        Files.writeString(workingDirectory.resolve("api.yaml"), "openapi: 3.0.3");

        try (final var openApi = new ResolverMap().resolve(getOpenApiLocation(workingDirectory, "api.yaml"))) {
            assertEquals("openapi: 3.0.3", new String(openApi.readAllBytes(), UTF_8));
        }
    }

    /**
     * A relative reference in the document is resolved against the directory of the link's target.
     */
    @DisabledOnOs(value = WINDOWS, disabledReason = "Creating a symbolic link needs a privilege there")
    @ParameterizedTest
    @ValueSource(strings = {"linked/../api.yaml", "link.yaml"})
    void openApiBehindSymbolicLinkIsFound(String location, @TempDir Path dir) throws Exception {
        final var workingDirectory = Files.createDirectory(dir.resolve("100%"));
        final var nested = Files.createDirectories(dir.resolve("target/nested"));
        final var document = Files.writeString(dir.resolve("target/api.yaml"), "openapi: 3.0.3");
        Files.createSymbolicLink(workingDirectory.resolve("linked"), nested);
        Files.createSymbolicLink(workingDirectory.resolve("link.yaml"), document);

        assertEquals(document.toRealPath().toString(), getOpenApiLocation(workingDirectory, location));
    }

    @Test
    void openApiLocationIsDecodedOnce(@TempDir Path dir) throws Exception {
        final var workingDirectory = Files.createDirectory(dir.resolve("100%"));
        Files.writeString(workingDirectory.resolve("my api.yaml"), "openapi: 3.0.3");

        try (final var openApi = new ResolverMap().resolve(getOpenApiLocation(workingDirectory, "my%20api.yaml"))) {
            assertEquals("openapi: 3.0.3", new String(openApi.readAllBytes(), UTF_8));
        }
    }

    private static String getOpenApiLocation(Path workingDirectory, String location) throws Exception {
        final var cl = new MembraneCommandLine();
        cl.parse(new String[]{"oas", "-l", location});
        return inWorkingDirectory(workingDirectory, () -> RouterCLI.getLocation(cl));
    }

    private static void verifyInWorkingDirectory(Path workingDirectory, String... args) throws Exception {
        final var cl = new MembraneCommandLine();
        cl.parse(args);
        RouterCLI.verifyConfiguration(inWorkingDirectory(workingDirectory, () -> RouterCLI.getRulesFile(cl)));
    }

    private static String inWorkingDirectory(Path workingDirectory, Callable<String> lookup) throws Exception {
        final var previous = System.setProperty("user.dir", workingDirectory.toString());
        try {
            return lookup.call();
        } finally {
            System.setProperty("user.dir", previous);
        }
    }

    /**
     * Argon2 defines only 0x10 and 0x13, so the range 16..19 wrongly accepted 17 and 18. Bouncy
     * Castle then threw "unknown Argon2 version" - after the password prompt had already run.
     * Every unsupported value gets the same message, whether it is inside that range or not.
     */
    @ParameterizedTest
    @ValueSource(strings = {"0", "17", "18", "20", "-1"})
    void argon2VersionRejectsUndefinedVersions(String version) throws ParseException {
        MembraneCommandLine cl = new MembraneCommandLine();
        cl.parse(new String[]{"argon2id", "-v", version});

        assertEquals("Invalid value for -v: %s is not a supported Argon2 version. Use 16 (0x10) or 19 (0x13).".formatted(version),
                assertThrows(InvalidOptionValueException.class, () -> RouterCLI.getArgon2Version(cl)).getMessage());
    }

    @ParameterizedTest
    @ValueSource(ints = {16, 19})
    void argon2VersionAcceptsDefinedVersions(int version) throws ParseException {
        MembraneCommandLine cl = new MembraneCommandLine();
        cl.parse(new String[]{"argon2id", "-v", String.valueOf(version)});

        assertEquals(version, RouterCLI.getArgon2Version(cl));
    }

    @Test
    void argon2VersionDefaultsTo19() throws ParseException {
        MembraneCommandLine cl = new MembraneCommandLine();
        cl.parse(new String[]{"argon2id"});

        assertEquals(19, RouterCLI.getArgon2Version(cl));
    }

    /**
     * <code>oas -l ...</code> opened the port before init() had created the transport, so the
     * subcommand always died with a NullPointerException. Starting the router must open the port
     * and leave the router running, see issue #3216.
     */
    @Test
    void initRouterByOpenApiSpecStartsRouter() throws Exception {
        int port = freePort();
        MembraneCommandLine cl = new MembraneCommandLine();
        cl.parse(new String[]{"oas", "-l", "src/test/resources/configuration/openapi/simple.oas.yml", "-p", String.valueOf(port)});

        Router router = RouterCLI.initRouterByOpenApiSpec(cl);
        try {
            assertTrue(router.isRunning());
            assertDoesNotThrow(() -> {
                try (Socket socket = new Socket()) {
                    socket.connect(new InetSocketAddress("localhost", port), 2000);
                }
            });
        } finally {
            router.stop();
        }
    }

    /**
     * <code>start</code> is documented as "Same function as command omitted", but <code>-t</code> was
     * gated on no command being given, so <code>start -t</code> parsed the option and then started the
     * gateway for real instead of only verifying the configuration, see issue #3217.
     */
    @ParameterizedTest
    @ValueSource(strings = {"-t", "--test"})
    void startWithTestOptionIsADryRun(String spelling) throws ParseException {
        MembraneCommandLine cl = new MembraneCommandLine();
        cl.parse(new String[]{"start", spelling, "src/test/resources/configuration/dry-run.apis.yaml"});

        assertTrue(RouterCLI.isDryRun(cl));
    }

    @Test
    void startWithoutTestOptionIsNoDryRun() throws ParseException {
        MembraneCommandLine cl = new MembraneCommandLine();
        cl.parse(new String[]{"start", "-c", "src/test/resources/configuration/dry-run.apis.yaml"});

        assertFalse(RouterCLI.isDryRun(cl));
    }

    /**
     * Tests if the basepath is set on the configuration object. If not the resolving of
     * the openapi file in the config will fail.
     */
    @Test
    void basepath() throws Exception {
        var logger = (Logger) LogManager.getRootLogger();

        var appender = new TestAppender("TestAppender");
        appender.start();
        logger.addAppender(appender);

        Router router = null;
        try {
            router = RouterCLI.initRouterByYAML("src/test/resources/configuration/config.apis.yaml");
            appender.awaitContainsOrThrow("running", Duration.ofSeconds(10));
        } finally {
            if (router != null) {
                router.stop();
            }
            logger.removeAppender(appender);
            appender.stop();
        }
    }

    @Test
    void propertiesOptionCanBeRepeated() throws ParseException {
        final var cl = new MembraneCommandLine();
        cl.parse(new String[]{"--properties", "a.properties", "-c", "apis.yaml", "--properties", "b.properties"});

        assertEquals(List.of("a.properties", "b.properties"), cl.getCommand().getOptionValues("properties"));
    }

    @Test
    void propertiesOptionIsAcceptedByStart() throws ParseException {
        final var cl = new MembraneCommandLine();
        cl.parse(new String[]{"start", "--properties", "a.properties"});

        assertEquals(List.of("a.properties"), cl.getCommand().getOptionValues("properties"));
    }

    @Test
    void noPropertiesOption() throws ParseException {
        final var cl = new MembraneCommandLine();
        cl.parse(new String[]{"-c", "apis.yaml"});

        assertEquals(List.of(), cl.getCommand().getOptionValues("properties"));
        assertEquals(Map.of(), RouterCLI.loadPropertyFiles(List.of()));
    }

    @Test
    void laterPropertyFileOverridesEarlierOne(@TempDir Path dir) throws IOException {
        final var first = Files.writeString(dir.resolve("first.properties"), "host=example.com\nport=8080\n");
        final var second = Files.writeString(dir.resolve("second.properties"), "port=9090\ndb.url=jdbc:h2:mem:test\n");

        assertEquals(Map.of("host", "example.com", "port", "9090", "db.url", "jdbc:h2:mem:test"),
                RouterCLI.loadPropertyFiles(List.of(first.toString(), second.toString())));
    }

    @Test
    void propertyFilesAreReadAsUtf8(@TempDir Path dir) throws IOException {
        final var file = Files.writeString(dir.resolve("app.properties"), "grüße=Grüße aus Bonn\n", UTF_8);

        assertEquals(Map.of("grüße", "Grüße aus Bonn"), RouterCLI.loadPropertyFiles(List.of(file.toString())));
    }

    @Test
    void byteOrderMarkIsNotPartOfTheFirstKey(@TempDir Path dir) throws IOException {
        final var first = Files.writeString(dir.resolve("first.properties"), "level=debug\n");
        final var second = Files.writeString(dir.resolve("second.properties"), "﻿level=info\n", UTF_8);

        assertEquals(Map.of("level", "info"), RouterCLI.loadPropertyFiles(List.of(first.toString(), second.toString())));
    }

    @Test
    void missingPropertyFile(@TempDir Path dir) {
        final var missing = dir.resolve("missing.properties").toString();

        assertEquals("Properties file '%s' not found.".formatted(missing),
                assertThrows(InvalidOptionValueException.class, () -> RouterCLI.loadPropertyFiles(List.of(missing))).getMessage());
    }

    @Test
    void propertyFileThatIsNotUtf8(@TempDir Path dir) throws IOException {
        final var file = Files.writeString(dir.resolve("latin1.properties"), "greeting=Grüße\n", ISO_8859_1).toString();

        assertEquals("Properties file '%s' is not valid UTF-8.".formatted(file),
                assertThrows(InvalidOptionValueException.class, () -> RouterCLI.loadPropertyFiles(List.of(file))).getMessage());
    }

    @Test
    void configurationUsesProperties(@TempDir Path dir) throws Exception {
        final var config = Files.writeString(dir.resolve("apis.yaml"), """
                api:
                  port: "#{props.port}"
                  path:
                    uri: "#{props['api.path']}"
                  flow:
                    - return:
                        status: 200
                """);
        setProperties(Map.of("port", "3456", "api.path", "/fruits"));
        try {
            final var router = new DefaultRouter();
            YamlRouterBootstrap.loadIntoRouter(router, config.toString());

            final var api = (APIProxy) router.getRuleManager().getRules().getFirst();
            assertEquals(3456, api.getKey().getPort());
            assertEquals("/fruits", api.getKey().getPath());
        } finally {
            setProperties(Map.of());
        }
    }

    @Test
    void dryRunEvaluatesPropertyForEnumValue(@TempDir Path dir) throws Exception {
        final var config = Files.writeString(dir.resolve("apis.yaml"), """
                api:
                  port: 2000
                  flow:
                    - log:
                        level: "#{props.level}"
                """);
        final var properties = Files.writeString(dir.resolve("app.properties"), "level=INFO");
        setProperties(RouterCLI.loadPropertyFiles(List.of(properties.toString())));
        try {
            assertDoesNotThrow(() -> RouterCLI.verifyConfiguration(config.toString()));
        } finally {
            setProperties(Map.of());
        }
    }

    @Test
    void dryRunEvaluatesPropertyForEnumListItem(@TempDir Path dir) throws Exception {
        final var config = Files.writeString(dir.resolve("apis.yaml"), """
                api:
                  port: 2000
                  flow:
                    - wsSecurity:
                        validate:
                          - decrypt:
                              allowedLegacyAlgorithms: ["#{props.algorithm}"]
                """);
        final var properties = Files.writeString(dir.resolve("app.properties"), "algorithm=aes256_cbc");
        setProperties(RouterCLI.loadPropertyFiles(List.of(properties.toString())));
        try {
            assertDoesNotThrow(() -> RouterCLI.verifyConfiguration(config.toString()));
        } finally {
            setProperties(Map.of());
        }
    }
}
