/* Copyright 2011 predic8 GmbH, www.predic8.com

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

import org.jetbrains.annotations.*;

import java.net.*;
import java.util.regex.*;

public record HostColonPort(boolean useSSL, String host, int port) {

    private static final Pattern pattern = Pattern.compile("^(https?)://(\\[[^]]+]|[^\\[:/?#]+)(?::(\\d+))?.*");

    /**
     *
     * @param useSSL To compute default ports
     * @param host Hostname, e.g. api.predic8.de, 127.0.0.1, [3:34:55]
     * @param port port number
     */
    public HostColonPort(boolean useSSL, String host, int port) {
        this.useSSL = useSSL;
        this.host = host;
        if (port != -1) {
            this.port = port;
        } else {
            this.port = useSSL ? 443 : 80;
        }
    }

    /**
     *
     * @param useSSL To compute default ports
     * @param hostAndPort e.g. api.predic8.de:443
     */
    public HostColonPort(boolean useSSL, String hostAndPort) {
        this(useSSL, hostPart(hostAndPort), portPart(hostAndPort, useSSL ? 443 : 80));
    }

    public HostColonPort(String host, int port) {
        this( port == 443 || port == 8443 , host, port);
    }

    public String getProtocol() {
        // TODO shouldn't this check useSSL instead?
        return (useSSL ? "https" : "http");
    }

    public String getUrl() {
        return "%s://%s".formatted(getProtocol(), this);
    }

    public URI toURI() throws URISyntaxException {
        return new URI(this.getProtocol(),null, this.host, this.port, null, null,null);
    }

    @Override
    public @NotNull String toString() {
        return host + ":" + port;
    }

    private static String hostPart(String addr) {
        var colon = addr.lastIndexOf(":");
        return (colon > -1 ? addr.substring(0, colon) : addr);
    }

    private static int portPart(String addr, int defaultValue) {
        var colon = addr.lastIndexOf(":");
        return (colon > -1 ? Integer.parseInt(addr.substring(colon + 1)) : defaultValue);
    }

    public static HostColonPort parse(String url) throws MalformedURLException {
        // The URI and URL classes are doing to much. They cause errors if the path has
        // special characters but we do not care about the path here.

        Matcher matcher = pattern.matcher(url);

        if(!matcher.matches())
            throw new MalformedURLException(url + " is not a valid URL");

        return new HostColonPort("https".equals(matcher.group(1)),
                matcher.group(2),
                getPortInteger(matcher.group(3)));
    }

    /**
     * Use -1 to trigger default port logic in HostColonPort
     * @param portStr String with an integer like 80, 443
     * @return Integer value
     */
    private static int getPortInteger(String portStr) {
        if (portStr == null)
            return -1;

        return Integer.parseInt(portStr);
    }
}
