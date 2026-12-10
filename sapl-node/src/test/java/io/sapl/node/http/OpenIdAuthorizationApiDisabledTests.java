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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatObject;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.test.annotation.DirtiesContext;

import lombok.val;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@DirtiesContext
@DisplayName("A node without the OpenID Authorization API")
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = "io.sapl.node.openid-authz-api.enabled=false")
class OpenIdAuthorizationApiDisabledTests extends ApiSwitchTestSupport {

    private static final JsonMapper JSON                    = JsonMapper.builder().build();
    private static final String     PROBLEM_DETAIL          = "#/components/schemas/ProblemDetail";
    private static final String     PROBLEM_OF_ATTRIBUTES   = "/paths/~1api~1attributes~1{attributeRepository}~1write/post/responses/400/content/application~1problem+json/schema/$ref";
    private static final String     PROBLEM_OF_SUBSCRIPTION = "/components/responses/MalformedSubscription/content/application~1problem+json/schema/$ref";

    @Test
    @DisplayName("answers no access evaluation, but still decides over the SAPL HTTP API")
    void whenOpenIdAuthzApiDisabledThenOnlyItAnswersNotFound() throws Exception {
        assertThat(status("POST", AUTHZEN_PATH, EVALUATION)).isEqualTo(404);
        assertThat(status("POST", DECIDE_ONCE, SUBSCRIPTION)).isEqualTo(200);
    }

    @Test
    @DisplayName("documents the SAPL HTTP API but not the OpenID Authorization API")
    void whenOpenIdAuthzApiDisabledThenItIsNotDocumented() throws Exception {
        assertThat(body(API_DOCS)).contains("/api/pdp").doesNotContain("/access/v1");
    }

    @Test
    @DisplayName("describes one problem detail, in the form both APIs answer with, that both refer to")
    void whenBothApisDescribedThenOneProblemDetailForBoth() throws Exception {
        val description = JSON.readTree(body(API_DOCS));

        assertThatObject(description).satisfies(
                actual -> assertThat(actual.at("/components/schemas/ProblemDetail/properties").propertyNames())
                        .containsExactlyInAnyOrder("title", "status", "detail"),
                actual -> assertThat(actual.at("/components/schemas/ProblemDetail/required").values())
                        .extracting(JsonNode::asString).containsExactlyInAnyOrder("title", "status"),
                actual -> assertThat(actual.at(PROBLEM_OF_ATTRIBUTES).asString()).isEqualTo(PROBLEM_DETAIL),
                actual -> assertThat(actual.at(PROBLEM_OF_SUBSCRIPTION).asString()).isEqualTo(PROBLEM_DETAIL));
    }
}
