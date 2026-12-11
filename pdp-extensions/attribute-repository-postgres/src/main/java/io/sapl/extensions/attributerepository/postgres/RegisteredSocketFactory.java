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

import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import javax.net.ssl.SSLSocketFactory;

import org.postgresql.ssl.WrappedFactory;

import lombok.val;

/**
 * The bridge from an SSL context to the PostgreSQL JDBC driver, which takes the
 * factory of its TLS sockets only as the name of a class. The provider
 * registers the socket factory of a context under a key and passes the key as
 * the argument of the factory in the connection properties. The driver
 * creates this class with the properties of each connection, and it wraps the
 * registered factory of the key. The driver verifies the host name itself.
 *
 * @since 5.0.0
 */
public final class RegisteredSocketFactory extends WrappedFactory {

    static final String ERROR_UNKNOWN_KEY = "No socket factory is registered for the PostgreSQL connection.";

    /** The connection property that carries the key of the registered factory. */
    static final String ARGUMENT = "sslfactoryarg";

    /** The factory of each open store on PostgreSQL with TLS. */
    private static final Map<String, SSLSocketFactory> FACTORIES = new ConcurrentHashMap<>();

    /**
     * Called by the driver for each connection.
     *
     * @param connectionProperties the properties of the connection
     * @throws IllegalStateException if the properties name no registered
     * factory
     */
    public RegisteredSocketFactory(Properties connectionProperties) {
        val key        = connectionProperties.getProperty(ARGUMENT);
        val registered = key == null ? null : FACTORIES.get(key);
        if (registered == null) {
            throw new IllegalStateException(ERROR_UNKNOWN_KEY);
        }
        factory = registered;
    }

    /**
     * @param socketFactory creates the sockets of the connections of a store
     * @return the key of the socket factory
     */
    static String register(SSLSocketFactory socketFactory) {
        val key = UUID.randomUUID().toString();
        FACTORIES.put(key, socketFactory);
        return key;
    }

    /**
     * Forgets a socket factory. A connection that still names its key is
     * refused.
     *
     * @param key the key of a socket factory
     */
    static void release(String key) {
        FACTORIES.remove(key);
    }
}
