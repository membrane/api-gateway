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

package com.predic8.membrane.core.cli;

import com.predic8.membrane.annot.yaml.ConfigurationParsingException;
import com.predic8.membrane.annot.yaml.YamlSyntaxException;
import com.predic8.membrane.core.config.spring.TrackingFileSystemXmlApplicationContext;
import com.predic8.membrane.core.exceptions.SpringConfigurationErrorHandler;
import com.predic8.membrane.core.openapi.serviceproxy.APIProxy;
import com.predic8.membrane.core.openapi.serviceproxy.OpenAPISpec;
import com.predic8.membrane.core.resolver.ResolverMap;
import com.predic8.membrane.core.resolver.ResourceRetrievalException;
import com.predic8.membrane.core.router.DefaultRouter;
import com.predic8.membrane.core.router.Router;
import com.predic8.membrane.core.router.RouterXmlBootstrap;
import com.predic8.membrane.core.router.hotdeploy.YamlRouterReloader;
import org.apache.commons.cli.ParseException;
import org.apache.commons.codec.binary.Hex;
import org.apache.commons.io.input.BOMInputStream;
import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.xml.XmlBeanDefinitionStoreException;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Scanner;

import static com.predic8.membrane.annot.Constants.*;
import static com.predic8.membrane.annot.yaml.spel.PropsPropertyAccessor.setProperties;
import static com.predic8.membrane.core.cli.util.JwkGenerator.generateJWK;
import static com.predic8.membrane.core.cli.util.JwkGenerator.privateJWKtoPublic;
import static com.predic8.membrane.core.config.spring.CheckableBeanFactory.InvalidConfigurationException;
import static com.predic8.membrane.core.config.spring.TrackingFileSystemXmlApplicationContext.handleXmlBeanDefinitionStoreException;
import static com.predic8.membrane.core.interceptor.authentication.SecurityUtils.buildArgon2idPCH;
import static com.predic8.membrane.core.openapi.serviceproxy.OpenAPISpec.YesNoOpenAPIOption.YES;
import static com.predic8.membrane.core.openapi.util.OpenAPIUtil.isOpenAPIMisplacedError;
import static com.predic8.membrane.core.proxies.ApiInfo.logInfosAboutStartedProxies;
import static com.predic8.membrane.core.proxies.RuleManager.RuleDefinitionSource.SPRING;
import static com.predic8.membrane.core.router.YamlRouterBootstrap.loadIntoRouter;
import static com.predic8.membrane.core.util.ExceptionUtil.concatMessageAndCauseMessages;
import static com.predic8.membrane.core.util.OSUtil.fixBackslashes;
import static com.predic8.membrane.core.util.URIUtil.pathFromFileURI;
import static com.predic8.membrane.core.util.text.TerminalColors.*;
import static java.lang.Integer.MAX_VALUE;
import static java.lang.Integer.MIN_VALUE;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.apache.commons.lang3.exception.ExceptionUtils.getMessage;
import static org.apache.commons.lang3.exception.ExceptionUtils.getRootCause;
import static org.apache.commons.lang3.exception.ExceptionUtils.getRootCauseMessage;

public class RouterCLI {

    private static final Logger log = LoggerFactory.getLogger(RouterCLI.class);

    public static void main(String[] args) {
        try {
            start(args);
        } catch (InvalidOptionValueException e) {
            fail(e.getMessage());
        } catch (ExitException ignored) {
            // Nothing logged on purpose. The exception is just to trigger exit at one place.
            // Do logging where the exception is thrown.
            System.exit(1);
        }
    }

    /**
     * Reports a usage error to the user and terminates. Not for internal failures: those belong in
     * the log, together with their stack trace.
     */
    private static void fail(String message) {
        System.err.println(message);
        System.exit(1);
    }

    private static void start(String[] args) {
        log.debug("CLI started with args: {}", Arrays.toString(args));
        var commandLine = getMembraneCommandLine(args);
        if (commandLine.getCommand().isOptionSet("h")) {
            commandLine.getCommand().printHelp();
            System.exit(0);
        }

        // Before the configuration is parsed, also for a dry run
        setProperties(loadPropertyFiles(commandLine.getCommand().getOptionValues("properties")));

        if (isDryRun(commandLine)) {
            dryRun(commandLine);
        }

        if (commandLine.getCommand().getName().equals("generate-jwk")) {
            generateJWK(commandLine);
            System.exit(0);
        }

        if (commandLine.getCommand().getName().equals("private-jwk-to-public")) {
            privateJwkToPublic(commandLine);
        }

        if (commandLine.getCommand().getName().equals("argon2id")) {
            argon2id(commandLine);
        }

        if (getRouter(commandLine) instanceof DefaultRouter dr)
            dr.waitFor();
    }

    /**
     * The {@code start} command is documented as behaving exactly like the command being omitted, so
     * {@code -t} must terminate after verifying the configuration there too, see issue #3217. Only the
     * root command and {@code start} declare {@code -t}, so the option alone decides.
     */
    static boolean isDryRun(MembraneCommandLine commandLine) {
        return commandLine.getCommand().isOptionSet("t");
    }

    private static void privateJwkToPublic(MembraneCommandLine commandLine) {
        privateJWKtoPublic(
                commandLine.getCommand().getTrimmedOptionValue("i"),
                commandLine.getCommand().getTrimmedOptionValue("o"),
                commandLine.getCommand().isOptionSet("overwrite"));
        System.exit(0);
    }

    private static void argon2id(MembraneCommandLine commandLine) {
        try {
            String password = commandLine.getCommand().getOptionValue("pass");
            String salt = commandLine.getCommand().getTrimmedOptionValue("s");

            int v = getArgon2Version(commandLine);
            int i = commandLine.getCommand().getIntOptionValue("i", 3, 1, MAX_VALUE);
            int m = commandLine.getCommand().getIntOptionValue("m", 65536, 1, MAX_VALUE);
            int p = commandLine.getCommand().getIntOptionValue("p", 1, 1, MAX_VALUE);
            if (password == null) {
                System.out.println("Enter password to hash:");
                Scanner s = new Scanner(System.in);
                password = s.nextLine();
            }
            byte[] s = salt == null ? null : Hex.decodeHex(salt.toCharArray());
            if (s == null) {
                SecureRandom random = new SecureRandom();
                s = new byte[16];
                random.nextBytes(s);
            }

            System.out.println(buildArgon2idPCH(password.getBytes(StandardCharsets.UTF_8), s, v, i, m, p));
        } catch (InvalidOptionValueException e) {
            fail(e.getMessage());
        } catch (Exception e) {
            fail(getExceptionMessageWithCauses(e));
        }
        System.exit(0);
    }

    /**
     * Argon2 defines only the versions 0x10 (16) and 0x13 (19); Bouncy Castle rejects any other value.
     */
    static int getArgon2Version(MembraneCommandLine commandLine) {
        int version = commandLine.getCommand().getIntOptionValue("v", 19, MIN_VALUE, MAX_VALUE);
        if (version != 16 && version != 19)
            throw new InvalidOptionValueException("Invalid value for -v: %d is not a supported Argon2 version. Use 16 (0x10) or 19 (0x13).".formatted(version));
        return version;
    }

    /**
     * Reads the files given with {@code --properties} as UTF-8, with or without a byte order mark. Relative paths are resolved against the
     * working directory. An entry in a later file overrides the same key in an earlier one.
     *
     * @throws InvalidOptionValueException if a file cannot be read
     */
    static Map<String, String> loadPropertyFiles(List<String> files) {
        final var properties = new HashMap<String, String>();
        for (final var file : files) {
            final var loaded = new Properties();
            // An editor may save UTF-8 with a byte order mark; Properties.load would make it part of the first key.
            // The decoder reports malformed input instead of replacing it, as Files.newBufferedReader does.
            try (final var reader = new InputStreamReader(BOMInputStream.builder().setPath(Path.of(file.trim())).get(), UTF_8.newDecoder())) {
                loaded.load(reader);
            } catch (NoSuchFileException e) {
                throw new InvalidOptionValueException("Properties file '%s' not found.".formatted(file));
            } catch (CharacterCodingException e) {
                throw new InvalidOptionValueException("Properties file '%s' is not valid UTF-8.".formatted(file));
            } catch (IOException | IllegalArgumentException e) {
                throw new InvalidOptionValueException("Could not read properties file '%s': %s".formatted(file, e.getMessage()));
            }
            loaded.stringPropertyNames().forEach(key -> properties.put(key, loaded.getProperty(key)));
        }
        return properties;
    }

    private static void dryRun(MembraneCommandLine commandLine) {
        try {
            verifyConfiguration(getRulesFile(commandLine));
        } catch (ConfigurationParsingException e) {
            // Like on startup: the root cause would repeat the parser's own message
            System.err.println(describeConfigurationParsingError(e));
            System.exit(1);
        } catch (Throwable e) {
            System.err.println(getExceptionMessageWithCauses(e));
            System.exit(1);
        }
        System.exit(0);
    }

    /**
     * Parses the configuration file to verify it is valid, without opening any ports. Supports both
     * the YAML and the legacy XML configuration formats, selected by file extension.
     */
    static void verifyConfiguration(String config) throws Exception {
        if (config.endsWith(".yaml") || config.endsWith(".yml")) {
            loadIntoRouter(new DefaultRouter(), config);
        } else {
            new TrackingFileSystemXmlApplicationContext(new String[]{config}, false).refresh();
        }
    }

    public static String getExceptionMessageWithCauses(Throwable throwable) {
        StringBuilder result = new StringBuilder();
        result.append("Exception: ").append(getMessage(throwable)).append("\n");
        String rootCauseMessage = getRootCauseMessage(throwable);
        if (!rootCauseMessage.equals(getMessage(throwable))) {
            result.append("Root cause: ").append(rootCauseMessage);
        }
        return result.toString();
    }

    /**
     * The message, the root cause if it adds something, and the highlighted YAML. The YAML is
     * rendered on a best-effort basis: a failure there must never mask the actual error message
     * (see #3041).
     */
    static String describeConfigurationParsingError(ConfigurationParsingException e) {
        var report = "";
        try {
            report = e.getFormattedReport();
        } catch (Exception ex) {
            log.debug("Could not render YAML error report.", ex);
        }
        return "%s%s%s\n%s%s".formatted(RED(), e.getMessage(), RESET(), describeRootCause(e), report);
    }

    /**
     * Some messages leave the reason to the cause, e.g. "Could not read included file" for a file
     * that is not UTF-8. A syntax error's cause only repeats the parser's message in its own form.
     */
    private static String describeRootCause(ConfigurationParsingException e) {
        if (e instanceof YamlSyntaxException)
            return "";
        final var root = getRootCause(e);
        if (root == null || root == e || repeatsMessage(e, root))
            return "";
        return "Root cause: %s\n".formatted(getMessage(root));
    }

    /**
     * A {@link FileSystemException} such as {@link java.nio.file.AccessDeniedException} names only the
     * file, which the message usually names, too: the reason is its type.
     */
    private static boolean repeatsMessage(Exception e, Throwable root) {
        if (root instanceof FileSystemException)
            return false;
        return root.getMessage() == null || String.valueOf(e.getMessage()).contains(root.getMessage());
    }

    private static @NotNull Router getRouter(MembraneCommandLine commandLine) {
        try {
            return switch (commandLine.getCommand().getName()) {
                case "oas" -> initRouterByOpenApiSpec(commandLine);
                case "yaml" -> initRouterByYAML(commandLine, "l");
                default -> initRouterByConfig(commandLine);
            };
        } catch (InvalidConfigurationException e) {
            String errorMsg = concatMessageAndCauseMessages(e);
            if (isOpenAPIMisplacedError(errorMsg)) {
                log.error("Fatal error caused by <openapi /> element. Make sure it is the first element of the API.\n{}", errorMsg);
            } else {
                log.error("Fatal error: {}", errorMsg);
            }
        } catch (ConfigurationParsingException e) {
            // Keep with one param to log otherwise first color code will be ignored!
            log.error("{}", describeConfigurationParsingError(e));
        } catch (ExitException ignored) {
            // do nothing
        } catch (InvalidOptionValueException e) {
            fail(e.getMessage());
        } catch (Exception ex) {
            SpringConfigurationErrorHandler.handleRootCause(ex, log);
        }
        System.exit(1);
        // Will never be reached
        return null;
    }

    private static Router initRouterByConfig(MembraneCommandLine commandLine) throws Exception {
        String config = getRulesFile(commandLine);
        if (config.endsWith(".xml")) {
            var router = initRouterByXml(config);
            logStartupMessage();
            return router;
        }
        if (config.endsWith(".yaml") || config.endsWith(".yml")) {
            return initRouterByYAML(config);
        }
        throw new RuntimeException("Unsupported file extension.");
    }

    static Router initRouterByOpenApiSpec(MembraneCommandLine commandLine) throws Exception {
        var router = new DefaultRouter();
        router.getRuleManager().addProxy(getApiProxy(commandLine), SPRING);
        router.start();
        logInfosAboutStartedProxies(router.getRuleManager());
        logStartupMessage();
        return router;
    }

    private static Router initRouterByYAML(MembraneCommandLine commandLine, String option) throws Exception {
        return initRouterByYAML(commandLine.getCommand().getTrimmedOptionValue(option));
    }

    static Router initRouterByYAML(String location) throws Exception {
        var router = new DefaultRouter();
        router.setConfigurationReloader(new YamlRouterReloader(router, loadIntoRouter(router, location)));
        router.start();
        logInfosAboutStartedProxies(router.getRuleManager());
        logStartupMessage();
        return router;
    }

    private static @NotNull APIProxy getApiProxy(MembraneCommandLine commandLine) throws IOException {
        APIProxy api = new APIProxy();
        api.setPort(commandLine.getCommand().getIntOptionValue("p", 2000, 1, 65535));
        api.setOpenapi(List.of(getOpenAPISpec(commandLine)));
        return api;
    }

    private static @NotNull OpenAPISpec getOpenAPISpec(MembraneCommandLine commandLine) throws IOException {
        OpenAPISpec spec = new OpenAPISpec();
        spec.location = getLocation(commandLine);

        if (commandLine.getCommand().isOptionSet("v"))
            spec.setValidateRequests(YES);
        if (commandLine.getCommand().isOptionSet("V"))
            spec.setValidateResponses(YES);
        return spec;
    }

    static String getLocation(MembraneCommandLine commandLine) throws IOException {
        String location = commandLine.getCommand().getTrimmedOptionValue("l");

        if (location == null || location.isEmpty())
            throw new InvalidOptionValueException("Invalid value for -l: the OpenAPI location must not be empty.");
        if (location.startsWith("http://") || location.startsWith("https://")) return location;

        File locFile = new File(location);
        if (locFile.isAbsolute()) return locFile.getCanonicalPath();

        // Escaped last: symbolic links can only be followed in the real path
        return escapePercent(new File(getUserDir(), pathFromFileURI(location)).getCanonicalPath());
    }

    private static Router initRouterByXml(String config) throws Exception {
        try {
            return RouterXmlBootstrap.initByXML(config);
        } catch (XmlBeanDefinitionStoreException e) {
            handleXmlBeanDefinitionStoreException(e);
        }
        throw new RuntimeException("Router could not be initialized");
    }

    private static MembraneCommandLine getMembraneCommandLine(String[] args) {
        MembraneCommandLine cl = new MembraneCommandLine();

        try {
            cl.parse(args);
        } catch (CommandParseException e) {
            System.err.println(e.getMessage());
            e.getCommand().printHelp();
            System.exit(1);
        } catch (ParseException e) {
            System.err.println("Error parsing commandline " + e.getMessage());
            cl.getRootNamespace().printHelp();
            System.exit(1);
        }

        return cl;
    }

    static String getRulesFile(MembraneCommandLine cl) throws IOException {
        ResolverMap rm = new ResolverMap();
        if (hasConfiguration(cl)) {
            String filename = fixBackslashes(getConfiguration(cl));
            if (shouldResolveFile(filename)) {
                // absolute
                try (InputStream ignored = rm.resolve(filename)) {
                    return filename;
                } catch (ResourceRetrievalException e) {
                    System.err.printf("Could not open Membrane's configuration file: %s not found.%n", filename);
                    System.exit(1);
                }
            }
            return getRulesFileFromRelativeSpec(rm, filename);
        }
        return getDefaultConfig();
    }

    private static String getDefaultConfig() {
        String callerDir = System.getenv("MEMBRANE_CALLER_DIR");
        if (callerDir == null || callerDir.isEmpty()) {
            callerDir = getUserDir();
        }

        // Prio 1: dir/apis.yaml | dir/apis.yml
        String config = tryConfig(callerDir, "apis.yaml");
        if (config != null) return config;
        config = tryConfig(callerDir, "apis.yml");
        if (config != null) return config;

        // Prio 2: dir/proxies.xml
        config = tryConfig(callerDir, "proxies.xml");
        if (config != null) return config;

        String membraneHome = System.getenv(MEMBRANE_HOME);
        if (membraneHome != null && !membraneHome.isEmpty()) {
            String homeConf = membraneHome + File.separator + "conf";

            // Prio 3: home/apis.yaml | home/apis.yml
            config = tryConfig(homeConf, "apis.yaml");
            if (config != null) return config;
            config = tryConfig(homeConf, "apis.yml");
            if (config != null) return config;

            // Prio 4: home/proxies.xml
            config = tryConfig(homeConf, "proxies.xml");
            if (config != null) return config;
        }

        System.err.println("No configuration file found (apis.yaml, apis.yml or proxies.xml). Provide one of these or use -c <file>.");
        System.exit(1);
        throw new RuntimeException("No configuration file found."); // unreachable
    }

    static String tryConfig(String dir, String fileName) {
        if (dir == null || dir.isEmpty()) return null;
        File f = new File(dir, fileName);
        if (!f.isFile()) return null;
        try {
            return escapePercent(f.getCanonicalPath());
        } catch (IOException e) {
            return escapePercent(f.getAbsolutePath());
        }
    }

    private static String getConfiguration(MembraneCommandLine cl) {
        return cl.getCommand().isOptionSet("c") ?
                cl.getCommand().getTrimmedOptionValue("c") :
                cl.getCommand().getTrimmedOptionValue("t");
    }

    private static boolean hasConfiguration(MembraneCommandLine cl) {
        return cl.getCommand().isOptionSet("c") ||
               cl.getCommand().isOptionSet("t");
    }

    private static boolean shouldResolveFile(String s) {
        return s.startsWith("file:") || s.startsWith("/") || s.length() > 3 && s.startsWith(":/", 1);
    }

    private static String getRulesFileFromRelativeSpec(ResolverMap rm, String relativeFile) {
        String try1 = pathFromFileURI(ResolverMap.combine(prefix(getUserDir()), relativeFile));
        if (canResolveConfigurationFile(rm, try1, 1))
            return escapePercent(try1);

        String try2 = null;
        if (System.getenv(MEMBRANE_HOME) != null) {
            try2 = pathFromFileURI(ResolverMap.combine(prefix(System.getenv(MEMBRANE_HOME)), relativeFile));
            if (canResolveConfigurationFile(rm, try2, 2))
                return escapePercent(try2);
        }
        System.err.printf("Could not find Membrane's configuration file at %s%s%n", try1, try2 == null ? "" : " and not at " + try2);
        throw new ExitException();
    }

    private static boolean canResolveConfigurationFile(ResolverMap rm, String try1, int attempt) {
        try (InputStream ignored = rm.resolve(escapePercent(try1))) {
            return true;
        } catch (Exception e) {
            log.warn("Could not resolve path to configuration (path: {} attempt: {}).", try1, attempt);
        }
        return false;
    }

    /**
     * Escapes a {@code %} in the path of a file, because the resolver and the configuration loaders decode a location.
     */
    private static String escapePercent(String path) {
        return path.replace("%", "%25");
    }

    public static String getUserDir() {
        String userDir = fixBackslashes(System.getProperty("user.dir"));
        if (!userDir.endsWith("/"))
            return userDir + "/";
        return userDir;
    }

    private static String prefix(String dir) {
        File file = new File(dir);
        if (file.isAbsolute()) {
            return file.toURI().toString();
        }
        return dir;
    }

    private static void logStartupMessage() {
        log.info("{}{} {} up and running!{}", BRIGHT_CYAN(), PRODUCT_NAME, VERSION, RESET());
    }
}
