/* Copyright 2013 predic8 GmbH, www.predic8.com

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

   http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License. */
package com.predic8.membrane.core.interceptor.soap;

import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.router.TestRouter;
import com.predic8.membrane.core.util.BrokenOffChunkedBody;
import com.predic8.membrane.core.util.EmptyGzipBody;
import com.predic8.membrane.core.util.InvalidContentType;
import com.predic8.membrane.core.util.UndecodableBody;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.concurrent.atomic.AtomicBoolean;

import static com.predic8.membrane.core.http.Request.post;
import static com.predic8.membrane.core.interceptor.soap.SoapOperationExtractor.SOAP_OPERATION;
import static com.predic8.membrane.core.interceptor.soap.SoapOperationExtractor.SOAP_OPERATION_NS;
import static com.predic8.membrane.core.util.NetworkTestUtil.freePort;
import static com.predic8.membrane.core.util.RecordingServerTestUtil.startRecordingServer;
import static org.junit.jupiter.api.Assertions.*;

public class SoapOperationExtractorTest {

	private static SoapOperationExtractor extractor;

	@BeforeAll
	public static void setUp() {
		extractor = new SoapOperationExtractor();
	}

	@Test
	public void extract() throws Exception {

		Exchange exc = getExchange("soapOperationExtractor/getBuecher.xml");

		extractor.handleRequest(exc);

		assertEquals("getBuecher", exc.getProperty(SOAP_OPERATION));
		assertEquals("http://predic8.de", exc.getProperty(SOAP_OPERATION_NS));

	}

	@Test
	public void notSoap() throws Exception {

		Exchange exc = getExchange("soapOperationExtractor/notSoap.xml");

		extractor.handleRequest(exc);

		assertNull(exc.getProperty(SOAP_OPERATION));
		assertNull(exc.getProperty(SOAP_OPERATION_NS));

	}

	@Test
	public void nonEmptyHeader() throws Exception {

		Exchange exc = getExchange("soapOperationExtractor/getBuecherWithHeader.xml");

		extractor.handleRequest(exc);

		assertEquals("getBuecher", exc.getProperty(SOAP_OPERATION));
		assertEquals("http://predic8.de", exc.getProperty(SOAP_OPERATION_NS));

	}

	@Test
	public void doesNotFetchExternalDtd() throws Exception {
		var received = new AtomicBoolean(false);
		int port = freePort();
		TestRouter router = startRecordingServer(port, received);
		try {
			String maliciousSoap = """
					<?xml version='1.0'?>
					<!DOCTYPE s SYSTEM 'http://127.0.0.1:%d/x.dtd'>
					<s:Envelope xmlns:s='http://schemas.xmlsoap.org/soap/envelope/'>
					  <s:Body><op xmlns='http://example.com/'/></s:Body>
					</s:Envelope>
					""".formatted(port);
			Exchange exc = post("/test").body(maliciousSoap).buildExchange();
			extractor.handleRequest(exc);
		} finally {
			router.stop();
		}
		assertFalse(received.get(), "SoapOperationExtractor must not fetch external DTD");
	}


	@ParameterizedTest
	@EnumSource
	void requestWithInvalidContentTypeIsRejected(InvalidContentType contentType) throws Exception {
		contentType.assertRequestIsRejected(extractor, """
				<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body><op xmlns="http://example.com/"/></s:Body></s:Envelope>""");
	}

	@ParameterizedTest
	@EnumSource
	void emptyGzipRequestIsPassedOn(EmptyGzipBody empty) throws Exception {
		empty.assertRequestIsPassedOn(extractor);
	}

	@ParameterizedTest
	@EnumSource
	void requestWithUndecodableBodyIsRejected(UndecodableBody undecodable) throws Exception {
		undecodable.assertRequestIsRejected(extractor, """
				<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body><op xmlns="http://example.com/"/></s:Body></s:Envelope>""");
	}

	@ParameterizedTest
	@EnumSource
	void requestWithBrokenOffChunkedBodyIsRejected(BrokenOffChunkedBody brokenOff) throws Exception {
		brokenOff.assertRequestIsRejected(extractor, """
				<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body><op xmlns="http://example.com/"/></s:Body></s:Envelope>""");
	}

	private Exchange getExchange(String path) throws Exception {
		return post("/test").body(getClass().getClassLoader().getResourceAsStream(path)).buildExchange();
	}

}
