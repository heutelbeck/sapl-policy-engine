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
package io.sapl.extensions.attributerepository;

import javax.net.ssl.SSLContext;

import org.jspecify.annotations.Nullable;
import org.springframework.boot.ssl.SslBundle;

/**
 * How a database instance connects to its database. With an SSL bundle the
 * connection uses TLS, trusts the certificates of the bundle, verifies the
 * host name and enables only the cipher suites and protocols the options of
 * the bundle name. Without one the connection is in clear text, which an
 * instance allows only with {@code allow-insecure-transport}.
 *
 * @param sslBundle the trust and the keys of the TLS connection, or
 * {@code null} for a connection in clear text
 * @since 5.0.0
 */
public record TransportSecurity(@Nullable SslBundle sslBundle) {

    /**
     * @return a connection in clear text
     */
    public static TransportSecurity plainText() {
        return new TransportSecurity(null);
    }

    /**
     * @param sslBundle the trust and the keys of the connection
     * @return a TLS connection with the bundle
     */
    public static TransportSecurity tls(SslBundle sslBundle) {
        return new TransportSecurity(sslBundle);
    }

    /**
     * @return whether the connection is in clear text
     */
    public boolean isPlainText() {
        return sslBundle == null;
    }

    /**
     * @return an SSL context of the bundle whose sockets and engines enable
     * only the cipher suites and protocols the options of the bundle name, or
     * {@code null} for a connection in clear text
     * @throws InvalidSettingsException if the options name a cipher suite or a
     * protocol the JVM does not support
     */
    public @Nullable SSLContext sslContext() {
        return sslBundle == null ? null : OptionsSslContext.of(sslBundle);
    }

    /**
     * @throws InvalidSettingsException if the options of the bundle name a
     * cipher suite or a protocol the JVM does not support
     */
    void requireSupportedOptions() {
        sslContext();
    }
}
