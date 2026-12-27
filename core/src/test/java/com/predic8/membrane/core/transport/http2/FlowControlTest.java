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

package com.predic8.membrane.core.transport.http2;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class FlowControlTest {

    /**
     * A SETTINGS ACK can update the connection's initial window size on the receiver thread while a stream is being
     * constructed. The constructor must take one consistent snapshot for ourWindowSize, ourWindowSizeStep and
     * initialWindowSize; otherwise exceedsWindow() grants no credit for the increase and valid DATA is reset with
     * FLOW_CONTROL_ERROR.
     */
    @Test
    void constructorTakesOneConsistentInitialWindowSizeSnapshot() {
        // First read sees 65535; a SETTINGS ACK lands and later reads see 131070.
        Settings settings = new Settings() {
            private int reads;
            @Override
            public int getInitialWindowSize() {
                reads++;
                return reads == 1 ? 65535 : 131070;
            }
        };

        FlowControl flowControl = new FlowControl(1, null, settings);

        assertEquals(flowControl.ourWindowSize, flowControl.ourWindowSizeStep,
                "window size and window increment must come from the same snapshot");
        // The peer raised the initial window to 131070; 70000 bytes are within that window.
        assertFalse(flowControl.exceedsWindow(70000, 131070),
                "the increase must be credited against the window this stream started with");
    }
}
