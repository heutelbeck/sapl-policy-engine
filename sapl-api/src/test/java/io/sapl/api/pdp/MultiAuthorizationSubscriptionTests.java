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
package io.sapl.api.pdp;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import io.sapl.api.model.Value;
import lombok.val;

@DisplayName("MultiAuthorizationSubscription")
class MultiAuthorizationSubscriptionTests {

    @ValueSource(strings = { "", " ", "\t", "\u00a0\u001c" })
    @ParameterizedTest(name = "the id [{0}]")
    @DisplayName("blank subscription IDs are rejected at the API boundary")
    void whenSubscriptionIdIsBlankThenAddSubscriptionFails(String subscriptionId) {
        val              subscription    = AuthorizationSubscription.of(Value.of("subject"), Value.of("action"),
                Value.of("resource"));
        val              multi           = new MultiAuthorizationSubscription();
        ThrowingCallable addSubscription = () -> multi.addSubscription(subscriptionId, subscription);

        assertThatThrownBy(addSubscription).isInstanceOf(IllegalArgumentException.class)
                .hasMessage(MultiAuthorizationSubscription.ERROR_SUBSCRIPTION_ID_BLANK);
    }
}
