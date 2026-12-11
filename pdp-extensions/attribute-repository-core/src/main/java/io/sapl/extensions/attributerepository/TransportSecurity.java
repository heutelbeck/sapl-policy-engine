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

import java.security.GeneralSecurityException;

import javax.net.ssl.SSLContext;

import org.jspecify.annotations.Nullable;

import lombok.val;

/**
 * How a database instance connects to its database. With TLS the connection
 * trusts the certificates of the trust store of the JVM and verifies the host
 * name. A connection in clear text is one an instance allows only with
 * {@code allowInsecureTransport}.
 *
 * @since 5.0.0
 */
public enum TransportSecurity {

    /** A TLS connection that trusts the trust store of the JVM. */
    TLS,

    /** A connection in clear text. */
    PLAIN_TEXT;

    static final String ERROR_NO_TLS_CONTEXT = "This JVM cannot create a TLS context.";

    private static final String PROTOCOL = "TLS";

    /**
     * @return whether the connection is in clear text
     */
    public boolean isPlainText() {
        return this == PLAIN_TEXT;
    }

    /**
     * @return an SSL context that trusts the certificates the trust store of
     * the JVM holds now, or {@code null} for a connection in clear text
     * @throws InvalidSettingsException if the JVM cannot create a TLS context
     */
    public @Nullable SSLContext sslContext() {
        if (isPlainText()) {
            return null;
        }
        try {
            val context = SSLContext.getInstance(PROTOCOL);
            // Without trust managers the context reads the trust store of the JVM. One it cannot read
            // gives a context that trusts no certificate.
            context.init(null, null, null);
            return context;
        } catch (GeneralSecurityException e) {
            throw new InvalidSettingsException(ERROR_NO_TLS_CONTEXT, e);
        }
    }
}
