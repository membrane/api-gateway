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
package com.predic8.membrane.core.interceptor.oauth2client.rf;

import com.predic8.membrane.core.exchange.snapshots.AbstractExchangeSnapshot;
import com.predic8.membrane.core.exchange.snapshots.RequestSnapshot;
import com.predic8.membrane.core.interceptor.oauth2.authorizationservice.AuthorizationService;
import com.predic8.membrane.core.interceptor.oauth2client.OriginalExchangeStore;
import com.predic8.membrane.core.interceptor.session.Session;
import com.predic8.membrane.core.util.URIFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.Map;

import static com.predic8.membrane.core.http.Request.get;
import static com.predic8.membrane.core.interceptor.oauth2client.rf.OAuth2CallbackRequestHandler.MEMBRANE_EXCHANGE_NOT_FOUND;
import static com.predic8.membrane.core.interceptor.session.SessionManager.SESSION_PARAMETER_STATE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class OAuth2CallbackRequestHandlerTest {

    private final AuthorizationService auth = mock(AuthorizationService.class);

    /**
     * Method and header names are written to the backend as they are, so a restored request with a line break in
     * one of them is refused whatever store it comes from.
     */
    @ParameterizedTest
    @CsvSource({
            "'POST / HTTP/1.1\r\nX: y\r\n\r\nGET', X-Name",
            "'', X-Name",
            "POST, 'X: y\r\nInjected'",
            "POST, 'X Name'",
            "POST, ''"
    })
    void originalRequestWithInvalidMethodOrHeaderNameIsRefused(String method, String headerName) throws Exception {
        final var e = assertThrows(OAuth2Exception.class, () -> callbackWithOriginalRequest(method, headerName));

        assertEquals(MEMBRANE_EXCHANGE_NOT_FOUND, e.getError());
        assertEquals(400, e.getResponse().getStatusCode());
        verify(auth, never()).codeTokenRequest(any(), any(), any(), any());
    }

    @Test
    void originalRequestWithValidMethodAndHeaderNameIsAccepted() throws Exception {
        callbackWithOriginalRequest("POST", "X-Name");

        verify(auth).codeTokenRequest(any(), any(), any(), any());
    }

    private void callbackWithOriginalRequest(String method, String headerName) throws Exception {
        final var request = new RequestSnapshot();
        request.setMethod(method);
        request.setHeader(Map.of(headerName, "value"));
        final var snapshot = new AbstractExchangeSnapshot();
        snapshot.setRequest(request);
        snapshot.setOriginalRequestUri("/foo");

        final var store = mock(OriginalExchangeStore.class);
        when(store.reconstruct(any(), any(), any())).thenReturn(snapshot);

        final var session = new Session();
        session.put(SESSION_PARAMETER_STATE, "abc");

        final var exc = get("/oauth2callback?code=1234&state=security_token%3Dabc").buildExchange();
        exc.setOriginalRequestUri("/oauth2callback?code=1234&state=security_token%3Dabc");

        final var handler = new OAuth2CallbackRequestHandler();
        handler.init(new URIFactory(), auth, store, null, new SessionAuthorizer(), mock(PublicUrlManager.class),
                "oauth2callback", false, false);
        handler.handleRequest(exc, session);
    }
}
