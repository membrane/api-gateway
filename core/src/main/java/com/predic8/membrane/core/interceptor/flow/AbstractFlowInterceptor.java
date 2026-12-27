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

package com.predic8.membrane.core.interceptor.flow;

import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.interceptor.AbstractInterceptor;
import com.predic8.membrane.core.interceptor.Interceptor;

import java.util.ArrayList;
import java.util.List;

import static com.predic8.membrane.core.interceptor.FlowController.recordAbortionReason;

public abstract class AbstractFlowInterceptor extends AbstractInterceptor {

    protected List<Interceptor> interceptors = new ArrayList<>();

    public List<Interceptor> getFlow() {
        return interceptors;
    }

    public void setFlow(List<Interceptor> flow) {
        this.interceptors = flow;
    }

    @Override
    public void init() {
        super.init();
        for (Interceptor i : interceptors)
            i.init(router,proxy);
    }

    protected void createProblemDetails(Flow flow, Interceptor interceptor, Exchange exc, Exception e) {
        recordAbortionReason(exc, e);
        router.getFlowController().setErrorResponse(exc, interceptor.getDisplayName(), flow, e);
    }
}
