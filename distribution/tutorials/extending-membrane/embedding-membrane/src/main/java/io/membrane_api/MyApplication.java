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

package io.membrane_api;

import com.predic8.membrane.core.openapi.serviceproxy.APIProxy;
import com.predic8.membrane.core.openapi.serviceproxy.APIProxyKey;
import com.predic8.membrane.core.router.DefaultRouter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * A Java application with Membrane inside.
 */
public class MyApplication {

    private static final Logger log = LoggerFactory.getLogger(MyApplication.class);

    public static void main(String[] args) throws Exception {
        // Same as an api with port, target and flow in YAML
        var api = new APIProxy();
        api.setName("Embedded API");
        api.setKey(new APIProxyKey(2000));
        api.getTarget().setUrl("https://api.predic8.de");
        api.getFlow().add(new GreetingInterceptor("Hello from my application!"));

        var router = new DefaultRouter();
        router.add(api);
        router.start(); // Call router.stop() to shut the gateway down
        log.info("Gateway is listening on port 2000.");
    }
}
