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
package com.predic8.membrane.core.interceptor.groovy;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.http.Request;
import com.predic8.membrane.core.router.DummyTestRouter;
import com.predic8.membrane.test.TestAppender;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.Logger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationContext;

import java.util.Map;

import static com.predic8.membrane.core.http.MimeType.APPLICATION_JSON;
import static com.predic8.membrane.core.http.Response.ok;
import static com.predic8.membrane.core.interceptor.FlowController.ABORTION_REASON;
import static com.predic8.membrane.core.interceptor.Outcome.ABORT;
import static com.predic8.membrane.core.interceptor.Outcome.CONTINUE;
import static com.predic8.membrane.core.interceptor.Outcome.RETURN;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@SuppressWarnings("unchecked")
public class GroovyInterceptorTest {

	private final static ObjectMapper om = new ObjectMapper();

	private final ApplicationContext applicationContext = mock(ApplicationContext.class);

	DummyTestRouter router;
	Exchange exc;

	@BeforeEach
	void setup() {
		router = new DummyTestRouter();
		router.setApplicationContext(applicationContext);
		when(applicationContext.getBean("abc")).thenReturn("OK");
		exc = new Exchange(null);
		exc.setRequest(new Request());
	}

	@Test
	void requestSetProperty() throws Exception {

		GroovyInterceptor i = new GroovyInterceptor() {{
			src = """
				exc.setProperty('foo', 'bar')
				def b = spring.getBean('abc')
				CONTINUE""";
		}};
		i.init(router);

		assertEquals(CONTINUE, i.handleRequest(exc));
		assertEquals("bar", exc.getProperty("foo"));
		verify(applicationContext, times(1)).getBean("abc");
	}

	@Test
	void header() throws Exception {

		GroovyInterceptor i = new GroovyInterceptor() {{
			src = """
			header.add('Baz','Bar');
			CONTINUE""";
		}};
		i.init(router);

		assertEquals(CONTINUE, i.handleRequest(exc));
		assertEquals("Bar", exc.getRequest().getHeader().getFirstValue("Baz"));
	}

	@Test
	void requestObj() throws Exception {

		exc.getRequest().setBodyContent("ABC".getBytes());

		GroovyInterceptor i = new GroovyInterceptor() {{
			src = """
				header.add('body',message.bodyAsStringDecoded);
				CONTINUE""";
		}};
		i.init(router);

		assertEquals(CONTINUE, i.handleRequest(exc));
		assertEquals("ABC", exc.getRequest().getHeader().getFirstValue("body"));
	}

	@Test
	void properties() throws Exception {

		exc.getProperties().put("answer","42");

		GroovyInterceptor i = new GroovyInterceptor() {{
			src = """
				properties['thing']='towel'
				header.add('answer',properties['answer']);
				CONTINUE""";
		}};
		i.init(router);

		assertEquals(CONTINUE, i.handleRequest(exc));
		assertEquals("42", exc.getRequest().getHeader().getFirstValue("answer"));
		assertEquals("towel", exc.getProperty("thing"));
	}

	@Test
	void property() throws Exception {

		exc.getProperties().put("answer","42");

		GroovyInterceptor i = new GroovyInterceptor() {{
			src = """
				property['thing']='towel'
				header.add('answer',property['answer']);
				CONTINUE""";
		}};
		i.init(router);

		assertEquals(CONTINUE, i.handleRequest(exc));
		assertEquals("42", exc.getRequest().getHeader().getFirstValue("answer"));
		assertEquals("towel", exc.getProperty("thing"));
	}

	@Test
	void request() throws Exception {
		GroovyInterceptor i = new GroovyInterceptor() {{
			src = "new Request.Builder().body('EFG').build()";
		}};
		i.init(router);

		assertEquals(CONTINUE, i.handleRequest(exc));
		assertEquals("EFG", exc.getRequest().getBodyAsStringDecoded());
	}

	@Test
	public void response() throws Exception {
		GroovyInterceptor i = new GroovyInterceptor() {{
			src = "Response.ok().body('ABCD').build()";
		}};
		i.init(router);

		assertEquals(RETURN, i.handleRequest(exc));
		assertEquals("ABCD", exc.getResponse().getBodyAsStringDecoded());
	}

	@Test
	void returnMap() throws Exception {
		exc.setResponse(ok().build());

		GroovyInterceptor i = new GroovyInterceptor() {{
			src = "[id:7, name: 'Roller', desc: 'äöüÄÖÜ']";
		}};
		i.init(router);

		assertEquals(CONTINUE, i.handleResponse(exc));
		assertTrue(exc.getResponse().isJSON());
		Map<String,Object> m = om.readValue(exc.getResponse().getBodyAsStringDecoded(),Map.class);
		assertEquals("Roller", m.get("name"));
		assertEquals("äöüÄÖÜ", m.get("desc"));
	}

	/**
	 * Unlike with Javascript, a returned list is ignored: a script that ends with list.each {...} returns the list.
	 */
	@Test
	void returnedListIsIgnored() throws Exception {
		exc.getRequest().setBodyContent("foo".getBytes());

		GroovyInterceptor i = new GroovyInterceptor() {{
			src = "['a', 'b'].each { property.put(it, 'seen') }";
		}};
		i.init(router);

		assertEquals(CONTINUE, i.handleRequest(exc));
		assertEquals("foo", exc.getRequest().getBodyAsStringDecoded());
		assertEquals("seen", exc.getProperty("b"));
	}

	@Test
	public void jsonRequest() throws Exception {

		exc.getRequest().setBodyContent("""
				{"id":7,"city":"Bonn"}""".getBytes());
		exc.getRequest().getHeader().setContentType(APPLICATION_JSON);

		GroovyInterceptor i = new GroovyInterceptor();
		i.setSrc("""
				header.add('id','id-'+json['id']);
				header.add('city',json.city);""");
		i.init(router);

		assertEquals(CONTINUE, i.handleRequest(exc));
		assertEquals("id-7", exc.getRequest().getHeader().getFirstValue("id"));
		assertEquals("Bonn", exc.getRequest().getHeader().getFirstValue("city"));
	}

	/**
	 * Makes sure that https://github.com/membrane/api-gateway/issues/761 is staying fixed.
	 */
	@Test
	void shouldNotSetEmptyResponseInResponseFlowWhenGetResponseEqualsNull() throws Exception {
		GroovyInterceptor i = new GroovyInterceptor() {{
			src = "// do nothing";
		}};
		i.init(router);
		i.handleAbort(exc);
		assertNull(exc.getResponse());
	}

	/**
	 * E.g. a script in an abort block after a script in the request flow returned ABORT.
	 */
	@Test
	void responseFlowWithoutResponse() throws Exception {
		GroovyInterceptor i = new GroovyInterceptor() {{
			src = """
				// json is mentioned, so the body would be parsed as JSON
				exc.setProperty('statusCode', statusCode)
				CONTINUE""";
		}};
		i.init(router);

		assertEquals(CONTINUE, i.handleResponse(exc));
		assertTrue(exc.getProperties().containsKey("statusCode"));
		assertNull(exc.getProperty("statusCode"));
		assertNull(exc.getResponse());
	}

	@Test
	void returnResponseInResponseFlowWithoutResponse() throws Exception {
		GroovyInterceptor i = new GroovyInterceptor() {{
			src = "Response.ok('created in abort').build()";
		}};
		i.init(router);

		assertEquals(RETURN, i.handleResponse(exc));
		assertEquals("created in abort", exc.getResponse().getBodyAsStringDecoded());
	}

	@Test
	void returnString() throws Exception {
		exc.setResponse(ok().build());
		GroovyInterceptor i = new GroovyInterceptor() {{
			src = "'Some String'";
		}};
		i.init(router);
		i.handleResponse(exc);
		assertEquals("Some String",exc.getResponse().getBodyAsStringDecoded());
	}

	@Test
	void builtInFunctionWithoutPrefix() throws Exception {
		GroovyInterceptor i = new GroovyInterceptor() {{
			src = """
				header.add('X-Encoded', base64Encode('abc'))
				CONTINUE""";
		}};
		i.init(router);

		assertEquals(CONTINUE, i.handleRequest(exc));
		assertEquals("YWJj", exc.getRequest().getHeader().getFirstValue("X-Encoded"));
	}

	@Test
	void logToGroovyLogger() throws Exception {
		var logger = (Logger) LogManager.getLogger("com.predic8.membrane.groovy");
		var appender = new TestAppender("groovy-script");
		appender.start();
		logger.addAppender(appender);
		try {
			GroovyInterceptor i = new GroovyInterceptor() {{
				src = """
					log.info "Running in the ${flow} flow"
					CONTINUE""";
			}};
			i.init(router);

			assertEquals(CONTINUE, i.handleRequest(exc));
			assertTrue(appender.contains("Running in the REQUEST flow"));
		} finally {
			logger.removeAppender(appender);
			appender.stop();
		}
	}

	@Test
	void exceptionInScriptIsAbortionReason() throws Exception {
		GroovyInterceptor i = new GroovyInterceptor() {{
			src = "throw new RuntimeException('Something went wrong')";
		}};
		i.init(router);

		assertEquals(ABORT, i.handleRequest(exc));
		assertEquals(500, exc.getResponse().getStatusCode());
		var reason = assertInstanceOf(RuntimeException.class, exc.getProperty(ABORTION_REASON));
		assertEquals("Something went wrong", reason.getMessage());
	}

	@Test
	void unserializableResultIsAbortionReason() throws Exception {
		GroovyInterceptor i = new GroovyInterceptor() {{
			src = "[value: new Object()]";
		}};
		i.init(router);

		assertEquals(ABORT, i.handleRequest(exc));
		assertEquals(500, exc.getResponse().getStatusCode());
		assertInstanceOf(JsonProcessingException.class, exc.getProperty(ABORTION_REASON));
	}

	@Test
	void exceptionInScriptKeepsEarlierAbortionReason() throws Exception {
		var cause = new RuntimeException("Original cause");
		exc.setProperty(ABORTION_REASON, cause);
		GroovyInterceptor i = new GroovyInterceptor() {{
			src = "throw new RuntimeException('Something went wrong')";
		}};
		i.init(router);

		assertEquals(ABORT, i.handleRequest(exc));
		assertSame(cause, exc.getProperty(ABORTION_REASON));
	}
}
