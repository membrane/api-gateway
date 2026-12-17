/* Copyright 2009, 2012, 2015 predic8 GmbH, www.predic8.com

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

   http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License. */

package com.predic8.membrane.annot;

import javax.xml.namespace.QName;
import java.io.FileInputStream;
import java.util.Properties;

public class Constants {

	public static final String MEMBRANE_HOME = "MEMBRANE_HOME";

    // Java System Properties

    /**
     * System property set by start script based on MEMBRANE_DISABLE_TERM_COLORS detection.
     * Users should use the environment variable instead.
     */
    public static final String MEMBRANE_DISABLE_TERM_COLORS_PROPERTY = "membrane.disable.term.colors";

	/**
	 * Size of the IO buffer used for reading HTTP bodies.
	 */
	public static final String MEMBRANE_CORE_HTTP_BODY_BUFFERSIZE = "membrane.core.http.body.buffersize";
	public static final int MEMBRANE_CORE_HTTP_BODY_BUFFERSIZE_DEFAULT = 8192;

	/**
	 * Maximum size of an HTTP chunk in bytes. Limit is checked to avoid DoS attacks.
	 * Without this, a sender can trigger a 2 GiB byte[] allocation with just "7FFFFFFF\r\n
	 */
	public static final String MEMBRANE_CORE_HTTP_BODY_MAXCHUNKLENGTH = "membrane.core.http.body.maxchunklength";
	public static final int MEMBRANE_CORE_HTTP_BODY_MAXCHUNKLENGTH_DEFAULT = 100 * 1024 * 1024;

    public static final String CRLF = "" + ((char) 13) + ((char) 10);

	public static final byte[] CRLF_BYTES = { 13, 10 };

	public static final String VERSION;
	public static final String JSON_SCHEMA_VERSION;

	static {
		String version = "7.10"; // fallback
		String jsonSchemaVersion = "7.10.2-SNAPSHOT"; // fallback
		try {
			Properties p = new Properties(); // Production
			p.load(Constants.class.getResourceAsStream("/META-INF/maven/org.membrane-soa/service-proxy-core/pom.properties"));
			version = p.getProperty("version");
			jsonSchemaVersion = version;
		} catch (Exception e) {
			try {
				Properties p = new Properties(); // Development
				p.load(new FileInputStream("target/maven-archiver/pom.properties"));
				jsonSchemaVersion = p.getProperty("version");
				version = jsonSchemaVersion + " - DEVELOPMENT";
			} catch (Exception ignored) {
			}
		}
		VERSION = version;
		JSON_SCHEMA_VERSION = jsonSchemaVersion;
	}

	public static final String ISO_8859_1 = "ISO-8859-1";

	public static final String UNKNOWN = "unknown";

	public static final String NOT_APPLICABLE = "N/A";

	public static final String HTTP_VERSION_11 = "1.1";

	public static final String XMLNS_NS = "http://www.w3.org/2000/xmlns/";

	public static final String WSDL11_NS = "http://schemas.xmlsoap.org/wsdl/";

	public static final String WSDL_SOAP11_NS = "http://schemas.xmlsoap.org/wsdl/soap/";
	public static final String WSDL_SOAP12_NS = "http://schemas.xmlsoap.org/wsdl/soap12/";
	public static final String WSDL_HTTP_NS = "http://schemas.xmlsoap.org/wsdl/http/";

	public static final QName WSDL11_ADDRESS_SOAP11 = new QName(WSDL_SOAP11_NS, "address");
	public static final QName WSDL11_ADDRESS_SOAP12 = new QName(WSDL_SOAP12_NS,	"address");
	public static final QName WSDL11_ADDRESS_HTTP = new QName(WSDL_HTTP_NS, "address");

	public static final String XSD_NS = "http://www.w3.org/2001/XMLSchema";

	public static final String SOAP11_NS = "http://schemas.xmlsoap.org/soap/envelope/";
	public static final String SOAP12_NS = "http://www.w3.org/2003/05/soap-envelope";

	public enum SoapVersion { SOAP11, SOAP12, SOAP20, UNKNOWN }

	public static final String PRODUCT_NAME = "Membrane API Gateway";

	public static final String HTML_FOOTER = """
			Copyright &copy;2009-2026 <a href="https://predic8.com/">predic8 GmbH</a>.
			All Rights Reserved. See <a href="https://www.membrane-api.io">https://www.membrane-api.io</a> for documentation.
			""";


	/**
	 * Used for Request-to-XML and XML-to-Response conversions.
	 * See {@link REST2SOAPInterceptor}.
	 */
	public static final String HTTP_NS = "http://membrane-soa.org/schemas/http/v1/";

	/**
	 * The user agent string that will be sent when identifying as Membrane
	 */
	public static final String USERAGENT = "Membrane " + VERSION;


}
