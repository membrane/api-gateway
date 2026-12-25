/*
 *  Copyright 2026 predic8 GmbH, www.predic8.com
 *
 *    Licensed under the Apache License, Version 2.0 (the "License");
 *    you may not use this file except in compliance with the License.
 *    You may obtain a copy of the License at
 *
 *    http://www.apache.org/licenses/LICENSE-2.0
 *
 *    Unless required by applicable law or agreed to in writing, software
 *    distributed under the License is distributed on an "AS IS" BASIS,
 *    WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *    See the License for the specific language governing permissions and
 *    limitations under the License.
 */

package com.predic8.membrane.core.interceptor.flow.invocation.internalservice;

import com.predic8.membrane.core.proxies.*;
import org.junit.jupiter.api.*;

import static com.predic8.membrane.core.interceptor.flow.invocation.FlowTestInterceptors.*;
import static org.junit.jupiter.api.Assertions.*;

class QueryInternalRoutingTest extends AbstractInternalServiceRoutingInterceptorTest {

    protected void configure() throws Exception {

        api(api -> {
            api.setKey(new ServiceProxyKey("*","*",null,2000));
            api.add(A);
            api.getTarget().setUrl("internal://a");
        });

        // The target of an internal API is used as it is, the target of an API is first combined with the request path
        internal(api -> {
            api.setName("a");
            api.getTarget().setUrl("internal://b?x=1");
        });

        internal(api -> {
            api.setName("b");
            api.add(captureRoutingTestInterceptor);
            api.add(B,RETURN);
        });
    }

    @Test
    void test() {
        assertEquals(">a>b<b<a", call());

        // Only a path in the target replaces the request URI
        assertEquals("/original-path", captureRoutingTestInterceptor.uri);
    }
}
