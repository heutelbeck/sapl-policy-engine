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

import static io.sapl.node.SubscriptionSecretsFixtures.SECRETS;
import static io.sapl.node.http.SubscriptionSecretsNodeTests.subscription;
import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.test.annotation.DirtiesContext;

@DirtiesContext
@DisplayName("A node that allows the secrets of subscriptions in clear text")
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = "io.sapl.node.allow-unsealed-subscription-secrets=true")
class UnsealedSubscriptionSecretsNodeTests extends ApiSwitchTestSupport {

    @Test
    @DisplayName("decides on secrets in clear text")
    void whenSecretsAreInClearTextThenTheNodeDecides() throws Exception {
        assertThat(status("POST", DECIDE_ONCE, subscription(SECRETS))).isEqualTo(200);
    }
}
