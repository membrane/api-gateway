/* Copyright 2012 predic8 GmbH, www.predic8.com

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

   http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License. */

package com.predic8.membrane.examples.util;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.TestInstance;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.*;
import java.nio.file.Files;
import java.util.Enumeration;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static com.predic8.membrane.core.util.OSUtil.isWindows;
import static com.predic8.membrane.test.StringAssertions.replaceInFile;
import static java.io.File.separator;
import static java.lang.System.currentTimeMillis;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.Objects.requireNonNull;
import static org.apache.commons.io.FileUtils.*;

/**
 * Extracts the .zip distribution built by Maven.
 * <p>
 * A single instance per test class ({@link TestInstance.Lifecycle#PER_CLASS}) so that the
 * distribution and the gateway can be set up in {@code @BeforeAll} while still using the
 * instance methods that describe the example under test.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
public abstract class DistributionExtractingTestcase {

    protected static final Logger log = LoggerFactory.getLogger(DistributionExtractingTestcase.class.getName());

    public static final String MEMBRANE_LOG_LEVEL = "info";
    public static final String LOCALHOST_2000 = "http://localhost:2000";
    private static final long DELETE_TIMEOUT_MS = 10_000;
    /**
     * Generous, because Maven may have to download plugins and dependencies first.
     */
    private static final long MAVEN_TIMEOUT_MS = 180_000;

    private File unzipDir;
    private File membraneHome;
    protected File baseDir;

    /**
     * The directory of the example relative to <code>distribution/examples</code>
     */
    protected abstract String getExampleDirName();

    /**
     * The parameters to start the script with
     */
    protected String getParameters() {
        return "";
    }

    /**
     * The environment variables for the script
     */
    protected Map<String, String> getEnvs() {
        return Map.of();
    }

    @BeforeAll
    public void beforeAll() throws Exception {
        log.info("unzipping router distribution");

        File targetDir = getTargetDir();

        unzipDir = getUnzipDir(targetDir);

        // Left over by a test class whose cleanup failed, so it may be incomplete: never reuse it.
        if (unzipDir.exists())
            recursiveDelete(unzipDir);
        createDir(unzipDir);
        unzip(getZipFile(targetDir), unzipDir);

        membraneHome = requireNonNull(unzipDir.listFiles((dir, name) -> name.startsWith("membrane-api-gateway")))[0];

        replaceLog4JConfig();

        baseDir = getExampleDir(getExampleDirName());
        log.info("running test... in {}", baseDir);
    }

    @AfterAll
    public void done() {
        log.info("cleaning up...");
        recursiveDelete(unzipDir);
        log.info("cleaning up... done");
    }

    private static File getTargetDir() throws IOException {
        File targetDir = new File("target").getCanonicalFile();
        if (!targetDir.exists())
            throw new RuntimeException("membraneHome " + targetDir.getName() + " does not exist.");
        return targetDir;
    }

    private static File getZipFile(File targetDir) {
        File[] files = targetDir.listFiles((dir, name) -> name.startsWith("membrane-api-gateway") && name.endsWith(".zip"));
        if (files == null || files.length != 1) {
            throw new RuntimeException("Exactly one file matching membrane-api-gateway*.zip in %s expected!".formatted(targetDir));
        }
        return files[0];
    }

    private static File getUnzipDir(File targetDir) {
        return new File(targetDir, "examples-automatic");
    }

    private static void createDir(File dir) {
        if (!dir.mkdir())
            throw new RuntimeException("Could not mkdir " + dir.getAbsolutePath());
    }

    private void replaceLog4JConfig() throws IOException {
        File log4jproperties = new File(membraneHome, "conf" + separator + "log4j2.xml");
        if (!log4jproperties.exists())
            throw new RuntimeException("log4j2.xml does not exits.");

        var log4j2xml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <Configuration>
                    <Appenders>
                        <Console name="STDOUT" target="SYSTEM_OUT">
                            <PatternLayout pattern="%s" />
                        </Console>
                    </Appenders>
                    <Loggers>
                        <Logger name="com.predic8" level="%s" />
                        <Root level="warn">
                            <AppenderRef ref="STDOUT" />
                        </Root>
                    </Loggers>
                </Configuration>
                """.formatted("%d{ABSOLUTE} %5p %c{1}:%L %X - %m%n", MEMBRANE_LOG_LEVEL);
        writeStringToFile(
                log4jproperties,
                log4j2xml, UTF_8);
    }

    private static void recursiveDelete(File file) {
        if (file.isDirectory())
            //noinspection ConstantConditions
            for (File child : file.listFiles())
                recursiveDelete(child);
        deleteWithRetry(file);
    }

    /**
     * On Windows, the files and working directory of a killed gateway can stay locked for a moment
     * after the process has exited (e.g. while a virus scanner inspects them), so retry for a while.
     */
    private static void deleteWithRetry(File file) {
        final var deadline = currentTimeMillis() + DELETE_TIMEOUT_MS;
        while (true) {
            try {
                Files.delete(file.toPath());
                return;
            } catch (IOException e) {
                if (currentTimeMillis() >= deadline)
                    throw new RuntimeException(e);
            }
            try {
                Thread.sleep(100);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new RuntimeException(e);
            }
        }
    }

    private static void unzip(File zip, File target) throws IOException {
        try (ZipFile zipFile = new ZipFile(zip)) {
            Enumeration<? extends ZipEntry> entries = zipFile.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (entry.isDirectory()) {
                    // Assume directories are stored parents first then children.
                    // This is not robust, just for demonstration purposes.
                    //noinspection ResultOfMethodCallIgnored
                    new File(target, entry.getName()).mkdir();
                } else {
                    final File zipEntryFile = new File(target, entry.getName());
                    if (!zipEntryFile.toPath().normalize().startsWith(target.toPath().normalize())) {
                        throw new IOException("Bad zip entry");
                    }
                    try (FileOutputStream fos = new FileOutputStream(zipEntryFile)) {
                        copyInputStream(zipFile.getInputStream(entry),
                                new BufferedOutputStream(fos));
                    }
                }
            }
        }
    }

    private static void copyInputStream(InputStream in, OutputStream out)
            throws IOException {
        byte[] buffer = new byte[1024];
        int len;

        while ((len = in.read(buffer)) >= 0)
            out.write(buffer, 0, len);

        in.close();
        out.close();
    }

    public File getExampleDir(String name) {
        File exampleDir = new File(membraneHome, "examples" + separator + name);
        if (!exampleDir.exists())
            throw new RuntimeException("Example dir %s does not exist.".formatted(exampleDir.getAbsolutePath()));
        return exampleDir;
    }

    public File getMembraneHome() {
        return membraneHome;
    }

    /**
     * Copies the H2 driver jar from the test classpath into Membrane's {@code lib} directory,
     * so a tutorial's datasource can be rewritten to an embedded H2 database.
     */
    protected void copyH2JarToMembraneLib() throws IOException {
        try {
            final var jar = new File(org.h2.Driver.class.getProtectionDomain()
                    .getCodeSource().getLocation().toURI());

            if (!jar.isFile() || !jar.getName().endsWith(".jar"))
                throw new AssertionError("H2 is not loaded from a jar: " + jar);

            copyFileToDirectory(jar, new File(membraneHome, "lib"));
        } catch (Exception e) {
            throw new IOException("Failed to locate/copy H2 jar.", e);
        }
    }

    protected String readFileFromBaseDir(String filename) throws IOException {
        return readFileToString(new File(baseDir, filename), UTF_8);
    }

    protected Process2 startServiceProxyScript() throws IOException, InterruptedException {
        return startServiceProxyScript(null, "membrane");
    }

    protected Process2 startServiceProxyScript(ConsoleWatcher watch) throws IOException, InterruptedException {
        return startServiceProxyScript(watch, "membrane");
    }

    protected Process2 startServiceProxyScript(ConsoleWatcher watch, String script) throws IOException, InterruptedException {
        Process2.Builder builder = new Process2.Builder().in(baseDir);
        if (watch != null)
            builder = builder.withWatcher(watch);
        return builder.script(script).withParameters(getParameters()).withEnv(getEnvs()).waitForMembrane().start();
    }

    protected String readFile(String s) throws IOException {
        return readFileToString(new File(baseDir, s), UTF_8);
    }

    /**
     * Replace String a with b in file
     *
     * @param a String to be replaced
     * @param b String that replaces
     * @throws IOException Problem accessing File
     */
    protected void replaceInFile2(String filename, String a, String b) throws IOException {
        replaceInFile(new File(baseDir, filename), a, b);
    }

    public InputStream getResourceAsStream(String filename) {
        return getClass().getClassLoader().getResourceAsStream(filename);
    }

    /**
     * @param projectDir directory of the Maven project, relative to the example directory
     */
    protected void mavenPackage(String projectDir) throws Exception {
        BufferLogger logger = new BufferLogger();
        try (Process2 mvn = new Process2.Builder().in(baseDir).executable(mavenCommand("-f %s/pom.xml package".formatted(projectDir))).withWatcher(logger).start()) {
            int exitCode = mvn.waitForExit(MAVEN_TIMEOUT_MS);
            if (exitCode == 0)
                return;
            // The example depends on the SNAPSHOT artifacts of this build, which only `mvn install` puts into the local repository.
            if (logger.contains("Could not find artifact org.membrane-soa:"))
                throw new RuntimeException("Maven exited with code %d. The artifacts of this build are not in the local Maven repository. Run 'mvn install' (not 'mvn verify') first: %s".formatted(exitCode, logger));
            throw new RuntimeException("Maven exited with code %d: %s".formatted(exitCode, logger));
        }
    }

    protected String mavenCommand(String command) {
        return isWindows() ? "cmd /c mvn " + command : "mvn " + command;
    }
}
