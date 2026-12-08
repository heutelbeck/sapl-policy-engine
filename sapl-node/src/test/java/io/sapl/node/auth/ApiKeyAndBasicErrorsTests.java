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
package io.sapl.node.auth;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@DirtiesContext
@DisplayName("A node with API keys and HTTP Basic refusing a request without valid credentials")
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class ApiKeyAndBasicErrorsTests extends RefusedCredentialsTestSupport {

    @DynamicPropertySource
    static void apiKeysAndBasic(DynamicPropertyRegistry registry) {
        node(registry);
        registry.add("io.sapl.node.allow-api-key-auth", () -> "true");
        registry.add("io.sapl.node.allow-basic-auth", () -> "true");
    }

    @Override
    List<String> challenges() {
        return List.of(BASIC_CHALLENGE, BearerChallengeEntryPoint.BEARER_CHALLENGE);
    }

    @Override
    List<String> challengesOfScript() {
        return List.of(BearerChallengeEntryPoint.BEARER_CHALLENGE);
    }
}
