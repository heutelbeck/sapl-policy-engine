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

import static io.sapl.node.SubscriptionSecretsFixtures.NODE_KEY;
import static io.sapl.node.SubscriptionSecretsFixtures.SECRETS;
import static io.sapl.node.SubscriptionSecretsFixtures.sealedSecrets;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.ValueJsonMarshaller;
import lombok.val;

@DirtiesContext
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@DisplayName("A node with a key for the secrets of subscriptions")
class SubscriptionSecretsNodeTests extends ApiSwitchTestSupport {

    @DynamicPropertySource
    static void nodeKey(DynamicPropertyRegistry registry) {
        registry.add("io.sapl.pdp.embedded.secrets.private-key-paths[0]", () -> {
            try {
                val keyFile = pdpDirectory.resolve("node.jwk");
                Files.writeString(keyFile, NODE_KEY.toJSONString());
                return keyFile.toString();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
    }

    static String subscription(ObjectValue secrets) {
        return """
                { "subject": "alice", "action": "read", "resource": "file", "secrets": %s }"""
                .formatted(ValueJsonMarshaller.toJsonString(secrets));
    }

    @Test
    @DisplayName("decides on secrets sealed for its key")
    void whenSecretsAreSealedForTheNodeThenItDecides() throws Exception {
        assertThat(status("POST", DECIDE_ONCE, subscription(sealedSecrets()))).isEqualTo(200);
    }

    @Test
    @DisplayName("refuses secrets in clear text by default")
    void whenSecretsAreInClearTextThenTheNodeRefusesThem() throws Exception {
        assertThat(status("POST", DECIDE_ONCE, subscription(SECRETS))).isEqualTo(400);
    }

    @Test
    @DisplayName("decides on a subscription without secrets")
    void whenTheSubscriptionHasNoSecretsThenItDecides() throws Exception {
        assertThat(status("POST", DECIDE_ONCE, SUBSCRIPTION)).isEqualTo(200);
    }
}
