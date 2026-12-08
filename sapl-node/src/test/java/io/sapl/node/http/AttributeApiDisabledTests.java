/*
 * Copyright (C) 2017-2026 Dominic Heutelbeck (dominic@heutelbeck.com)
 *
 * SPDX-License-Identifier: Apache-2.0
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.sapl.node.http;

import static io.sapl.node.http.ProblemDetailAssertions.assertProblemDetail;
import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.http.HttpStatus;
import org.springframework.test.annotation.DirtiesContext;

import io.sapl.node.rsocket.pdp.RSocketPdpServerLifecycle;

@DirtiesContext
@DisplayName("A node without the Attribute API")
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = "io.sapl.node.attribute-api.enabled=false")
class AttributeApiDisabledTests extends ApiSwitchTestSupport {

    @Autowired
    private RSocketPdpServerLifecycle rsocket;

    @Test
    @DisplayName("changes no attribute value and answers a 404 without the type of an address without a value")
    void whenAttributeApiDisabledThenNoAttributeChange() throws Exception {
        assertProblemDetail(send("POST", ATTRIBUTE_PATH, ATTRIBUTE_VALUE), HttpStatus.NOT_FOUND,
                ProblemDetailErrorController.ERROR_NOT_FOUND);
    }

    @Test
    @DisplayName("still decides over HTTP, the OpenID Authorization API and RSocket")
    void whenAttributeApiDisabledThenPdpApiStillOn() throws Exception {
        assertThat(status("POST", DECIDE_ONCE, SUBSCRIPTION)).isEqualTo(200);
        assertThat(status("POST", AUTHZEN_PATH, EVALUATION)).isEqualTo(200);
        assertThat(rsocket.isRunning()).isTrue();
    }

    @Test
    @DisplayName("documents only the PDP API")
    void whenAttributeApiDisabledThenOnlyPdpApiDocumented() throws Exception {
        assertThat(body(API_DOCS)).contains("/api/pdp", "/access/v1").doesNotContain("/api/attributes");
    }
}
