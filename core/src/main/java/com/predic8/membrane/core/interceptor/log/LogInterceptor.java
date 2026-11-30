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

package com.predic8.membrane.core.interceptor.log;

import com.predic8.membrane.annot.MCAttribute;
import com.predic8.membrane.annot.MCElement;
import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.http.AbstractMessageObserver;
import com.predic8.membrane.core.http.Chunk;
import com.predic8.membrane.core.http.Message;
import com.predic8.membrane.core.http.ReadingBodyException;
import com.predic8.membrane.core.interceptor.Outcome;
import com.predic8.membrane.core.interceptor.lang.AbstractExchangeExpressionInterceptor;
import com.predic8.membrane.core.lang.ExchangeExpressionException;

import java.io.IOException;

import static com.predic8.membrane.core.interceptor.Interceptor.Flow.*;
import static com.predic8.membrane.core.interceptor.Outcome.CONTINUE;
import static com.predic8.membrane.core.interceptor.log.LogInterceptor.Level.INFO;
import static com.predic8.membrane.core.util.ExceptionUtil.getRootCause;
import static com.predic8.membrane.core.util.text.TerminalColors.*;
import static org.slf4j.LoggerFactory.getLogger;

/**
 * @description Logs request and response messages to the console or a log file, depending on the logging configuration.
 * By default it writes the start line, headers, and body of each message, with sensitive header values masked. Set
 * <code>message</code> to log the result of an expression instead of the full dump:
 * <pre><code>
 * flow:
 *   - log:
 *       message: Received ${method} ${path}
 * </code></pre>
 * Streamed bodies are logged chunk by
 * chunk. Output uses terminal colors per log level where supported; set the system property
 * <code>MEMBRANE_DISABLE_TERM_COLORS</code> to <code>true</code> or <code>false</code> to override color detection.
 * <p>See <a href="https://github.com/membrane/api-gateway/blob/master/distribution/tutorials/getting-started/30-Logging.yaml">tutorials/getting-started/30-Logging.yaml</a>.</p>
 * @topic 4. Monitoring, Logging and Statistics
 * @yaml
 * <pre><code>
 * api:
 *   port: 2000
 *   flow:
 *     - log:
 *         level: INFO
 *         body: false
 *   target:
 *     url: https://api.predic8.de
 * </code></pre>
 */
@MCElement(name = "log")
public class LogInterceptor extends AbstractExchangeExpressionInterceptor {

    public enum Level {
        TRACE, DEBUG, INFO, WARN, ERROR, FATAL
    }

    private Level level = INFO;
    private String category = LogInterceptor.class.getName();

    private String label = "";
    private boolean body = true;

    private boolean maskSensitive = true;

    private final SensitiveDataFilter filter = new SensitiveDataFilter();

    public LogInterceptor() {
        name = "log";
    }

    @Override
    public Outcome handleRequest(Exchange exc) {
        logMessage(exc, REQUEST);
        return CONTINUE;
    }

    @Override
    public Outcome handleResponse(Exchange exc) {
        logMessage(exc, RESPONSE);
        return CONTINUE;
    }

    @Override
    public void handleAbort(Exchange exc) {
        try {
            writeLog("==== Response(Exchange aborted) %s ===".formatted(label));
            logMessage(exc, ABORT);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private void logMessage(Exchange exc, Flow flow) {
        if (getMessage() != null && !getMessage().isEmpty()) {
            try {
                writeLog(exchangeExpression.evaluate(exc, flow, String.class));
            } catch (ExchangeExpressionException e) {
                checkExceptionWhileAccessingBody(e);
                getLogger(category).warn("Problems evaluating the expression {} . Message: {} Extensions: {}", getMessage(), e.getMessage(), e.getExtensions());
            }
            return;
        }

        writeLog("==== %s %s ===".formatted(flow, label));

        var msg = exc.getMessage(flow);
        if (msg == null)
            return;

        writeLog(filter.maskStartLine(msg));

        writeLog(dumpHeader(msg));

        try {
            if (!body || msg.isBodyEmpty())
                return;
        } catch (ReadingBodyException e) {
            writeLog("Error accessing body: " + e.getMessage());
            return;
        }

        // Accessing a stream message directly would block
        // Logs request and response streams.
        if (msg.isStream()) {
            // Log each chunk as it arrives
            msg.getBody().addObserver(new AbstractMessageObserver() {
                @Override
                public void bodyChunk(Chunk chunk) {
                    writeLog("%s %s Stream Event: %s".formatted(flow, label, chunk));
                }
            });
            return;
        }

        writeLog(dumpBody(msg));
    }

    private String dumpHeader(Message msg) {
        return "\nHeaders:\n" + dumpHeaderFields(msg);
    }

    private String dumpHeaderFields(Message msg) {
        return maskSensitive
                ? filter.getMaskedHeader(msg.getHeader()).toString()
                : msg.getHeader().toString();
    }

    private static String dumpBody(Message msg) {
        if (msg.isBinary()) {
            return "[Binary]";
        }

        try {
            return "Body:\n%s\n".formatted(msg.getBodyAsStringDecoded());
        } catch (Exception e) {
            checkExceptionWhileAccessingBody(e);
            return "Body: [error reading body: %s]".formatted(e.getMessage());
        }
    }

    private void writeLog(String msg) {
        switch (level) {
            case TRACE -> getLogger(category).trace(msg);
            case DEBUG -> getLogger(category).debug(msg);
            case INFO -> getLogger(category).info(brightBlue(msg));
            case WARN -> getLogger(category).warn(brightMagenta(msg));
            case ERROR, FATAL -> getLogger(category).error(brightRed(msg));
        }
    }

    private static void checkExceptionWhileAccessingBody(Exception e) {
        if (getRootCause(e) instanceof IOException ioe) {
            throw new RuntimeException(ioe);
        }
    }

    @Override
    public String getShortDescription() {
        return !getMessage().isEmpty() ? "Logs: '%s'".formatted(getMessage()) :
                "Logs the " + (body ? "headers of " : "") + "requests and responses" + " using Log4J's " + level.toString() + " level.";
    }

    @Override
    public String getDisplayName() {
        return "log";
    }

    /**
     * @description Whether to include message bodies in logs.
     *
     * <p><strong>Warning:</strong> Body logging can expose secrets or personal data. Prefer <code>false</code>
     * in production.</p>
     * @default true
     */
    @MCAttribute
    public void setBody(boolean body) {
        this.body = body;
    }

    /**
     * @description Expression whose result is logged instead of the full message dump. Evaluated in the configured
     * language against the current exchange.
     * @example Received ${method} ${path}
     */
    @MCAttribute
    public void setMessage(String message) {
        expression = message;
    }

    /**
     * @description Whether to mask sensitive header values such as Authorization, cookies, and API keys, replacing
     * them with ****.
     * @default true
     */
    @MCAttribute
    public void setMaskSensitive(boolean maskSensitive) {
        this.maskSensitive = maskSensitive;
    }

    /**
     * @description Log level for emitted messages.
     * <p>Values: TRACE, DEBUG, INFO, WARN, ERROR, FATAL. FATAL is logged at ERROR level, as SLF4J has no FATAL level.</p>
     * @default INFO
     * @example WARN
     */
    @MCAttribute
    public void setLevel(Level level) {
        this.level = level;
    }

    /**
     * @description Short label printed with each log line to distinguish multiple log interceptors.
     *
     * <p>Useful when several APIs share the same category but you want quick visual grouping.</p>
     * @example "After Transformation"
     * @default empty string
     */
    @SuppressWarnings("unused")
    @MCAttribute
    public void setLabel(String label) {
        this.label = label;
    }

    /**
     * @description Logger category to use.
     * <p>Allows routing logs into different appenders/targets via Logback/Log4j configuration.</p>
     * @default Fully qualified class name of <code>LogInterceptor</code> com.predic8.membrane.core.interceptor.log.LogInterceptor
     */
    @SuppressWarnings("unused")
    @MCAttribute
    public void setCategory(String category) {
        this.category = category;
    }

    public boolean isBody() {
        return body;
    }

    public String getMessage() {
        return expression;
    }

    public boolean isMaskSensitive() {
        return maskSensitive;
    }

    public Level getLevel() {
        return level;
    }

    public String getLabel() {
        return label;
    }

    @SuppressWarnings("unused")
    public String getCategory() {
        return category;
    }

}
