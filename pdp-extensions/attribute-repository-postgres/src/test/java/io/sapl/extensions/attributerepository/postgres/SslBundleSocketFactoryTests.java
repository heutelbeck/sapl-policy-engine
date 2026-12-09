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

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.ssl.SslBundle;

import lombok.val;

@DisplayName("SslBundleSocketFactory")
class SslBundleSocketFactoryTests {

    @Test
    @DisplayName("A connection whose properties carry the key of a registered socket factory gets its sockets, until the key is released")
    void whenKeyRegisteredThenSocketsOfTheFactoryUntilReleased() {
        val socketFactory = SslBundle.systemDefault().createSslContext().getSocketFactory();
        val key           = SslBundleSocketFactory.register(socketFactory);
        val properties    = new Properties();
        properties.setProperty(SslBundleSocketFactory.ARGUMENT, key);

        assertThat(new SslBundleSocketFactory(properties).getDefaultCipherSuites())
                .isEqualTo(socketFactory.getDefaultCipherSuites());
        SslBundleSocketFactory.release(key);

        assertThatIllegalStateException().isThrownBy(() -> new SslBundleSocketFactory(properties))
                .withMessage(SslBundleSocketFactory.ERROR_UNKNOWN_KEY);
    }

    @Test
    @DisplayName("A connection without a registered key is refused instead of connecting without the trust of a bundle")
    void whenKeyMissingOrUnknownThenRefused() {
        val withoutKey = new Properties();
        val unknownKey = new Properties();
        unknownKey.setProperty(SslBundleSocketFactory.ARGUMENT, "unknown");

        assertThatIllegalStateException().isThrownBy(() -> new SslBundleSocketFactory(withoutKey))
                .withMessage(SslBundleSocketFactory.ERROR_UNKNOWN_KEY);
        assertThatIllegalStateException().isThrownBy(() -> new SslBundleSocketFactory(unknownKey))
                .withMessage(SslBundleSocketFactory.ERROR_UNKNOWN_KEY);
    }
}
