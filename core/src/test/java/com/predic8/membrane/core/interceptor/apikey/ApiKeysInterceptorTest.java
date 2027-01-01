/* Copyright 2024 predic8 GmbH, www.predic8.com

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

   http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License. */
package com.predic8.membrane.core.interceptor.apikey;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.interceptor.apikey.extractors.ApiKeyExpressionExtractor;
import com.predic8.membrane.core.interceptor.apikey.extractors.ApiKeyExtractor;
import com.predic8.membrane.core.interceptor.apikey.extractors.ApiKeyHeaderExtractor;
import com.predic8.membrane.core.interceptor.apikey.extractors.ApiKeyQueryParamExtractor;
import com.predic8.membrane.core.interceptor.apikey.stores.inConfig.Key;
import com.predic8.membrane.core.interceptor.apikey.stores.inConfig.SimpleKeyStore;
import com.predic8.membrane.core.interceptor.apikey.stores.ApiKeyFileStore;
import com.predic8.membrane.core.interceptor.apikey.stores.UnauthorizedApiKeyException;
import com.predic8.membrane.core.router.DefaultRouter;
import com.predic8.membrane.core.router.DummyTestRouter;
import com.predic8.membrane.core.security.SecurityScheme;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.support.GenericApplicationContext;

import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static com.predic8.membrane.core.exchange.Exchange.SECURITY_SCHEMES;
import static com.predic8.membrane.core.http.MimeType.APPLICATION_PROBLEM_JSON;
import static com.predic8.membrane.core.http.Request.get;
import static com.predic8.membrane.core.http.Request.post;
import static com.predic8.membrane.core.interceptor.Outcome.CONTINUE;
import static com.predic8.membrane.core.interceptor.Outcome.RETURN;
import static com.predic8.membrane.core.interceptor.apikey.ApiKeysInterceptor.SCOPES;
import static com.predic8.membrane.core.router.YamlRouterBootstrap.loadIntoRouter;
import static java.util.List.of;
import static java.util.Objects.requireNonNull;
import static org.junit.jupiter.api.Assertions.*;

public class ApiKeysInterceptorTest {
    @TempDir
    Path directory;

    static final String keyHeader = "X-Api-Key";
    static final String apiKey = "73D29";
    static ApiKeyFileStore store;
    static ApiKeyFileStore mergeStore;
    static ApiKeyHeaderExtractor ahe;
    static ApiKeyQueryParamExtractor aqe;
    static ApiKeyExpressionExtractor aee;
    static ApiKeysInterceptor akiWithProp;
    static ApiKeysInterceptor akiWithoutProp;
    static ApiKeysInterceptor akiWithTwoStores;
    static ApiKeysInterceptor akiWithExpressionExtractor;

    @BeforeAll
    static void setup() {
        store = new ApiKeyFileStore();
        store.setLocation(getKeyfilePath("apikeys/keys.txt"));
        store.init(new DummyTestRouter());

        mergeStore = new ApiKeyFileStore();
        mergeStore.setLocation(getKeyfilePath("apikeys/merge-keys.txt"));
        mergeStore.init(new DummyTestRouter());

        ahe = new ApiKeyHeaderExtractor();
        aqe = new ApiKeyQueryParamExtractor();
        aee = new ApiKeyExpressionExtractor();
        aee.setExpression("json['api-key']");
        aee.init(new DummyTestRouter());

        akiWithProp = new ApiKeysInterceptor();
        akiWithProp.setExtractors(of(ahe));
        akiWithProp.setStores(of(store));
        akiWithProp.init(new DummyTestRouter());

        akiWithoutProp = new ApiKeysInterceptor();
        akiWithoutProp.setExtractors(of(ahe));
        akiWithoutProp.setRequired(false);
        akiWithoutProp.setStores(of(store));

        akiWithTwoStores = new ApiKeysInterceptor();
        akiWithTwoStores.setStores(of(store, mergeStore));

        akiWithExpressionExtractor = new ApiKeysInterceptor();
        akiWithExpressionExtractor.setExtractors(of(aee));
        akiWithExpressionExtractor.setStores(of(store));
    }

    @Test
    void handleRequestWithKeyInsideBody() throws URISyntaxException {
        Exchange exc = post("/").body("""
            {
                "foo": "bar",
                "api-key": "%s"
            }
        """.formatted(apiKey)).buildExchange();
        assertEquals(CONTINUE, akiWithExpressionExtractor.handleRequest(exc));
        assertEquals(Set.of("accounting", "management"), getScopes(exc));
    }

    @Test
    void handleRequestWithKeyRequiredWithValidApiKey() throws URISyntaxException {
        Exchange exc = get("/").header(keyHeader, apiKey).buildExchange();
        assertEquals(CONTINUE, akiWithProp.handleRequest(exc));
        assertEquals(Set.of("accounting", "management"), getScopes(exc));
    }

    @SuppressWarnings("unchecked")
    private static Set<String> getScopes(Exchange exc) {
        return ((List<SecurityScheme>) exc.getProperty(SECURITY_SCHEMES)).getFirst().getScopes();
    }

    @Test
    void handleRequestWithKeyRequiredWithInvalidApiKey() throws URISyntaxException {
        Exchange exc = get("/").header(keyHeader, "foo").buildExchange();
        assertEquals(RETURN, akiWithProp.handleRequest(exc));
        assertNull(exc.getProperty(SCOPES));
        assertEquals(403, exc.getResponse().getStatusCode());
        assertEquals(APPLICATION_PROBLEM_JSON, exc.getResponse().getHeader().getContentType());
    }

    @Test
    void handleRequestWithKeyRequiredWithoutApiKey() throws URISyntaxException {
        Exchange exc = get("/").buildExchange();
        assertEquals(RETURN, akiWithProp.handleRequest(exc));
        assertNull(exc.getProperty(SCOPES));
        assertEquals(401, exc.getResponse().getStatusCode());
        assertEquals(APPLICATION_PROBLEM_JSON, exc.getResponse().getHeader().getContentType());
    }

    @Test
    void blankHeaderIsTreatedAsMissingKey() throws Exception {
        assertMissingKey(get("/").header(keyHeader, "").buildExchange(), ahe);
        assertMissingKey(get("/").header(keyHeader, "  ").buildExchange(), ahe);
    }

    @Test
    void blankQueryParameterIsTreatedAsMissingKey() throws Exception {
        assertMissingKey(get("/?api-key=").buildExchange(), aqe);
    }

    @Test
    void blankExpressionResultIsTreatedAsMissingKey() throws Exception {
        assertMissingKey(post("/").body("""
            {"api-key": ""}""").buildExchange(), aee);
    }

    @Test
    void blankKeyDoesNotHideKeyOfNextExtractor() throws Exception {
        final var aki = new ApiKeysInterceptor();
        aki.setExtractors(of(ahe, aqe));
        aki.setStores(of(store));
        aki.init(new DummyTestRouter());
        final var exc = get("/?api-key=" + apiKey).header(keyHeader, "").buildExchange();
        assertEquals(CONTINUE, aki.handleRequest(exc));
        assertEquals(Set.of("accounting", "management"), getScopes(exc));
    }

    @Test
    void blankKeyGetsNoScopesWhenKeyIsOptional() throws Exception {
        final var aki = interceptorWithBlankKeyInStore(ahe);
        aki.setRequired(false);
        final var exc = get("/").header(keyHeader, "").buildExchange();
        assertEquals(CONTINUE, aki.handleRequest(exc));
        assertNull(exc.getProperty(SECURITY_SCHEMES));
    }

    private static void assertMissingKey(Exchange exc, ApiKeyExtractor extractor) {
        assertEquals(RETURN, interceptorWithBlankKeyInStore(extractor).handleRequest(exc));
        assertEquals(401, exc.getResponse().getStatusCode());
        assertNull(exc.getProperty(SECURITY_SCHEMES));
    }

    private static ApiKeysInterceptor interceptorWithBlankKeyInStore(ApiKeyExtractor extractor) {
        final var key = new Key();
        key.setValue("");
        key.setScopes(of("admin"));
        final var blankKeyStore = new SimpleKeyStore();
        blankKeyStore.setKeys(of(key));

        final var aki = new ApiKeysInterceptor();
        aki.setExtractors(of(extractor));
        aki.setStores(of(blankKeyStore));
        aki.init(new DummyTestRouter());
        return aki;
    }

    @Test
    void productionShowsDetailWithoutApiKey() throws Exception {
        final var exc = get("/").buildExchange();
        assertEquals(RETURN, productionInterceptor().handleRequest(exc));
        assertEquals(401, exc.getResponse().getStatusCode());
        assertEquals("Tried to access API key protected resource without key.", getDetail(exc));
    }

    @Test
    void productionShowsDetailWithInvalidApiKey() throws Exception {
        final var exc = get("/").header(keyHeader, "foo").buildExchange();
        assertEquals(RETURN, productionInterceptor().handleRequest(exc));
        assertEquals(403, exc.getResponse().getStatusCode());
        assertEquals("The provided API key is invalid.", getDetail(exc));
    }

    private static ApiKeysInterceptor productionInterceptor() {
        final var aki = new ApiKeysInterceptor();
        aki.setExtractors(of(ahe));
        aki.setStores(of(store));
        aki.init(DummyTestRouter.productionRouter());
        return aki;
    }

    private static String getDetail(Exchange exc) throws Exception {
        return new ObjectMapper().readTree(exc.getResponse().getBodyAsStringDecoded()).get("detail").asText();
    }

    @Test
    void handleRequestWithoutKeyRequiredWithApiKey() throws URISyntaxException {
        Exchange exc = get("/").header(keyHeader, apiKey).buildExchange();
        assertEquals(CONTINUE, akiWithoutProp.handleRequest(exc));
        assertEquals(Set.of("accounting", "management"), getScopes(exc));
    }

    @Test
    void handleRequestWithoutKeyRequiredWithInvalidApiKey() throws URISyntaxException {
        Exchange exc = get("/").header(keyHeader, "foo").buildExchange();
        assertEquals(CONTINUE, akiWithoutProp.handleRequest(exc));
        assertNull(exc.getProperty(SCOPES));
    }

    @Test
    void handleRequestWithoutKeyRequiredWithoutApiKey() throws URISyntaxException {
        Exchange exc = get("/").buildExchange();
        assertEquals(CONTINUE, akiWithoutProp.handleRequest(exc));
        assertNull(exc.getProperty(SCOPES));
    }


    @Test
    void handleRequestWithTwoStores() throws UnauthorizedApiKeyException {
        assertEquals(Set.of("finance", "internal", "account"), akiWithTwoStores.getScopes("5XF27"));
    }

    @Test
    void handleRequestWithKeyWithoutScopes() throws UnauthorizedApiKeyException {
        assertEquals( new HashSet<>(), akiWithProp.getScopes("L63NC"));
    }

    @Test
    void handleUnauthorizedKey() {
        assertThrows(UnauthorizedApiKeyException.class, () -> akiWithoutProp.getScopes("751B2"));
    }

    @Test
    void handleDuplicateApiKeys() {
        var dupeStore = new ApiKeyFileStore();
        dupeStore.setLocation(getKeyfilePath("apikeys/duplicate-api-keys.txt"));
        assertThrows(RuntimeException.class, () -> dupeStore.init(new DummyTestRouter()));
    }

    @Test
    void configuredStoreIsNotMergedWithOtherComponents() throws Exception {
        final var aki = initFromYaml("""
                    - apiKey:
                        stores:
                          - $ref: '#/components/mergeKeys'
                """);
        assertEquals(1, aki.getStores().size());
        assertEquals(Set.of("account", "internal"), aki.getScopes("5XF27"));
        assertThrows(UnauthorizedApiKeyException.class, () -> aki.getScopes(apiKey));
    }

    @Test
    void inlineStoreIsNotMergedWithComponents() throws Exception {
        final var aki = initFromYaml("""
                    - apiKey:
                        stores:
                          - simple:
                              - secret:
                                  value: inline
                """);
        assertEquals(Set.of(), aki.getScopes("inline"));
        assertThrows(UnauthorizedApiKeyException.class, () -> aki.getScopes(apiKey));
    }

    @Test
    void componentsAreUsedWithoutConfiguredStores() throws Exception {
        final var aki = initFromYaml("""
                    - apiKey: {}
                """);
        assertEquals(2, aki.getStores().size());
        assertEquals(Set.of("accounting", "management"), aki.getScopes(apiKey));
    }

    @Test
    void configuredStoreIsNotMergedWithSpringBeans() throws Exception {
        final var aki = new ApiKeysInterceptor();
        aki.setStores(of(mergeStore));
        aki.init(routerWithSpringBeans());
        assertEquals(Set.of("account", "internal"), aki.getScopes("5XF27"));
        assertThrows(UnauthorizedApiKeyException.class, () -> aki.getScopes(apiKey));
    }

    @Test
    void springBeansAreUsedWithoutConfiguredStores() throws Exception {
        final var aki = new ApiKeysInterceptor();
        aki.init(routerWithSpringBeans());
        assertEquals(Set.of("accounting", "management"), aki.getScopes(apiKey));
    }

    private static DefaultRouter routerWithSpringBeans() {
        final var context = new GenericApplicationContext();
        context.registerBean("keys", ApiKeyFileStore.class, () -> store);
        context.registerBean("mergeKeys", ApiKeyFileStore.class, () -> mergeStore);
        context.refresh();
        final var router = new DefaultRouter();
        router.setApplicationContext(context);
        return router;
    }

    private ApiKeysInterceptor initFromYaml(String flow) throws Exception {
        final var file = directory.resolve("apis.yaml");
        Files.writeString(file, """
                components:
                  keys:
                    apiKeyFileStore:
                      location: %s
                  mergeKeys:
                    apiKeyFileStore:
                      location: %s
                ---
                api:
                  port: 2000
                  flow:
                %s
                """.formatted(getKeyfilePath("apikeys/keys.txt"), getKeyfilePath("apikeys/merge-keys.txt"), flow));
        final var router = new DefaultRouter();
        loadIntoRouter(router, file.toString());
        final var aki = assertInstanceOf(ApiKeysInterceptor.class,
                router.getRuleManager().getRules().getFirst().getFlow().getFirst());
        aki.init(router);
        return aki;
    }

    private static String getKeyfilePath(String name) {
        return requireNonNull(ApiKeysInterceptorTest.class.getClassLoader().getResource(name)).toString();
    }
}
