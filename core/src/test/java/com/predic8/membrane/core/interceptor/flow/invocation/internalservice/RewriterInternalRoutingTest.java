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

import com.predic8.membrane.core.interceptor.rewrite.*;
import com.predic8.membrane.core.interceptor.rewrite.RewriteInterceptor.*;
import com.predic8.membrane.core.proxies.*;
import org.junit.jupiter.api.*;

import java.util.*;

import static com.predic8.membrane.core.interceptor.flow.invocation.FlowTestInterceptors.*;
import static org.junit.jupiter.api.Assertions.*;

class RewriterInternalRoutingTest extends AbstractInternalServiceRoutingInterceptorTest {

    protected void configure() throws Exception {

        api(api -> {
            api.setKey(new ServiceProxyKey("*","*",null,2000));
            api.add(A);
            api.getTarget().setUrl("internal://a");
        });

        // The request path is appended to the host and port of the target
        internal(api -> {
            api.setName("a");
            api.add(B, rewriter("^/original-(.*)", "$1"));
            api.setTarget(new Target("localhost", 2001));
        });

        api(api -> {
            api.setKey(new ServiceProxyKey("*","*",null,2001));
            api.add(captureRoutingTestInterceptor);
            api.add(C,RETURN);
        });
    }

    @Test
    void replacementWithoutLeadingSlash() {
        assertEquals(">a>b>c<c<b<a", call());
        assertEquals("/path", captureRoutingTestInterceptor.uri);
    }

    private static RewriteInterceptor rewriter(String from, String to) {
        final var rewriter = new RewriteInterceptor();
        rewriter.setMappings(List.of(new Mapping(from, to, null)));
        return rewriter;
    }
}
