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
package io.sapl.extensions.attributerepository.postgres;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import java.util.Properties;

import javax.net.ssl.SSLSocketFactory;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import lombok.val;

@DisplayName("RegisteredSocketFactory")
class RegisteredSocketFactoryTests {

    @Test
    @DisplayName("A connection whose properties carry the key of a registered socket factory gets its sockets, until the key is released")
    void whenKeyRegisteredThenSocketsOfTheFactoryUntilReleased() {
        val socketFactory = (SSLSocketFactory) SSLSocketFactory.getDefault();
        val key           = RegisteredSocketFactory.register(socketFactory);
        val properties    = new Properties();
        properties.setProperty(RegisteredSocketFactory.ARGUMENT, key);

        assertThat(new RegisteredSocketFactory(properties).getDefaultCipherSuites())
                .isEqualTo(socketFactory.getDefaultCipherSuites());
        RegisteredSocketFactory.release(key);

        assertThatIllegalStateException().isThrownBy(() -> new RegisteredSocketFactory(properties))
                .withMessage(RegisteredSocketFactory.ERROR_UNKNOWN_KEY);
    }

    @Test
    @DisplayName("A connection without a registered key is refused instead of connecting with another socket factory")
    void whenKeyMissingOrUnknownThenRefused() {
        val withoutKey = new Properties();
        val unknownKey = new Properties();
        unknownKey.setProperty(RegisteredSocketFactory.ARGUMENT, "unknown");

        assertThatIllegalStateException().isThrownBy(() -> new RegisteredSocketFactory(withoutKey))
                .withMessage(RegisteredSocketFactory.ERROR_UNKNOWN_KEY);
        assertThatIllegalStateException().isThrownBy(() -> new RegisteredSocketFactory(unknownKey))
                .withMessage(RegisteredSocketFactory.ERROR_UNKNOWN_KEY);
    }
}
