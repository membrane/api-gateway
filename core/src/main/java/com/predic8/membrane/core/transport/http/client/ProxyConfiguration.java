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

package com.predic8.membrane.core.transport.http.client;

import com.predic8.membrane.annot.MCAttribute;
import com.predic8.membrane.annot.MCChildElement;
import com.predic8.membrane.annot.MCElement;
import com.predic8.membrane.core.config.security.SSLParser;
import com.predic8.membrane.core.util.ConfigurationException;

import java.util.List;
import java.util.Objects;

import static com.predic8.membrane.core.transport.http.client.NoProxyList.parse;
import static com.predic8.membrane.core.util.security.BasicAuthenticationUtil.createAuthorizationHeader;

/**
 * @description <p>Configuration for an outbound HTTP proxy used by the HTTP client.
 *              </p>
 *              <p>Defines the proxy endpoint, optional authentication, and TLS settings.
 *              When configured, all outgoing requests are routed through the proxy.
 *              </p>
 *              <p>
 *              This element is typically used as a child of <code>httpClientConfig</code>. To use the proxy
 *              set in environment variables or JVM system properties instead, set <code>useSystemProxy</code>
 *              on <code>httpClientConfig</code>.
 *              </p>
 *
 * @yaml <pre><code>
 * configuration:
 *   httpClientConfig:
 *     proxy:
 *       host: localhost
 *       port: 3128
 *       authentication: true
 *       username: alice
 *       password: secret
 *       noProxy:
 *         - localhost
 *         - .internal.example.com
 *         - 10.0.0.0/8
 * </code></pre>
 */
@MCElement(name="proxy", component =false, id="proxy-configuration")
public class ProxyConfiguration {

	private String host;

	private int port;

	private boolean authentication;

	private String username;

	private String password;

	private SSLParser sslParser;

	private List<String> noProxy;

	private NoProxyList noProxyList;

	@Override
	public boolean equals(Object o) {
		if (this == o) return true;
		if (o == null || getClass() != o.getClass()) return false;
		ProxyConfiguration that = (ProxyConfiguration) o;
		return port == that.port
				&& authentication == that.authentication
				&& Objects.equals(host, that.host)
				&& Objects.equals(username, that.username)
				&& Objects.equals(password, that.password)
				&& Objects.equals(sslParser, that.sslParser)
				&& Objects.equals(noProxy, that.noProxy);
	}

	@Override
	public int hashCode() {
		return Objects.hash(host, port, authentication, username, password, sslParser, noProxy);
	}

	public String getHost() {
		return host;
	}

	/**
	 * @description The hostname or IP address of the proxy server.
	 *              Required for proxy usage.
	 * @example proxy.example.com
	 */
	@MCAttribute
	public void setHost(String host) {
		this.host = host;
	}

	public int getPort() {
		return port;
	}

	/**
	 * @description TCP port on which the proxy server is listening.
	 * @default 0
	 * @example 3128
	 */
	@MCAttribute
	public void setPort(int proxyPort) {
		this.port = proxyPort;
	}

	public String getPassword() {
		return password;
	}

	/**
	 * @description Password for authenticating with the proxy server.
	 *              Only used when authentication="true".
	 * @default (not set)
	 * @example secret
	 */
	@MCAttribute
	public void setPassword(String password) {
		this.password = password;
	}

	public String getUsername() {
		return username;
	}

	/**
	 * @description Username for authenticating with the proxy server.
	 *              Only used when authentication="true".
	 * @default (not set)
	 * @example user
	 */
	@MCAttribute
	public void setUsername(String username) {
		this.username = username;
	}

	public boolean isAuthentication() {
		return authentication;
	}

	/**
	 * @description Whether to send a Basic Authentication header with proxy requests.
	 *              If set to true, &lt;username&gt; and &lt;password&gt; must be provided.
	 *              For a plain HTTP target, the credentials are sent in the <code>Proxy-Authorization</code>
	 *              header of the request and replace a <code>Proxy-Authorization</code> header sent by the client.
	 *              For an HTTPS target, they are sent only with the <code>CONNECT</code> request that opens the tunnel,
	 *              and the request inside the tunnel carries the client's original header, if any.
	 *              After a plain HTTP attempt through the proxy, the client's original header is restored,
	 *              so a retry through an HTTPS tunnel or without the proxy does not carry the credentials,
	 *              and after the call the request holds the client's original header.
	 *              Whether a plain HTTP proxy removes the <code>Proxy-Authorization</code> header before
	 *              forwarding the request is up to the proxy.
	 * @default false
	 */
	@MCAttribute
	public void setAuthentication(boolean authentication) {
		this.authentication = authentication;
	}

	public SSLParser getSslParser() {
		return sslParser;
	}

	/**
	 * @description SSL configuration for connecting securely to HTTPS proxy servers.
	 *              This is used for TLS-encrypted proxy tunnels.
	 */
	@MCChildElement
	public void setSslParser(SSLParser sslParser) {
		this.sslParser = sslParser;
	}

	public List<String> getNoProxy() {
		return noProxy;
	}

	/**
	 * @description Hosts that are connected to directly instead of through the proxy,
	 *              with the semantics of the <code>NO_PROXY</code> environment variable. A host name such as
	 *              <code>example.com</code>, <code>.example.com</code> or <code>*.example.com</code> matches
	 *              the domain and all of its subdomains. An IPv4 or IPv6 address, optionally with a CIDR prefix,
	 *              matches targets given as an IP address. Host names are not resolved for this check.
	 *              <code>*</code> bypasses the proxy for every host. An entry followed by a port, such as
	 *              <code>internal.example.com:8080</code> or <code>[::1]:8080</code>, applies to that port only.
	 * @default (not set)
	 * @example [localhost, .internal.example.com, 10.0.0.0/8]
	 */
	@MCChildElement(allowForeign = true, order = 1)
	public void setNoProxy(List<String> noProxy) {
		final var parsed = noProxy != null ? parse(noProxy) : null;
		this.noProxy = noProxy != null ? List.copyOf(noProxy) : null;
		this.noProxyList = parsed;
	}

	/**
	 * @return true if requests to the host and port must not be sent through this proxy
	 */
	public boolean isBypassed(String host, int port) {
		return noProxyList != null && noProxyList.matches(host, port);
	}

	/**
	 * Rejects a proxy that cannot be used, instead of failing on the first request that is routed
	 * through it.
	 *
	 * @throws ConfigurationException if the host is missing, or if authentication is switched on
	 *                                without credentials
	 */
	public void validate() {
		if (host == null || host.isBlank())
			throw new ConfigurationException("The proxy needs a host, e.g. host=\"proxy.example.com\".");

		if (!authentication)
			return;

		if (username == null || password == null)
			throw new ConfigurationException(("The proxy %s:%d has authentication=\"true\", so it needs a username "
					+ "and a password. Set both, or remove authentication.").formatted(host, port));
	}

	/**
	 * The "Basic" authentication scheme defined in RFC 2617 does not properly define how to treat non-ASCII characters.
	 */
	public String getCredentials() {
		return createAuthorizationHeader(username, password);
	}

}
