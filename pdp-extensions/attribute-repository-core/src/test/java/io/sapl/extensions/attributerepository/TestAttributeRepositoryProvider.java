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

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;

import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.bind.Binder;

import lombok.val;

import static io.sapl.extensions.attributerepository.ProviderFields.bind;
import static io.sapl.extensions.attributerepository.ProviderFields.required;

/**
 * A provider of a fake database, registered for the tests. It requires the
 * field {@code host} and remembers the stores it created and the transport of
 * the last one. On the host {@link #FAILING_HOST} it fails like a driver whose
 * message carries a credential.
 */
public class TestAttributeRepositoryProvider implements AttributeRepositoryProvider {

    static final String TYPE              = "test";
    static final String FAILING_HOST      = "failing";
    static final String DRIVER_CREDENTIAL = "password=secret";
    static final int    MOST_VALUE_BYTES  = 16 * 1024 * 1024;

    static final List<FakeDatabase.Store>           STORES         = new CopyOnWriteArrayList<>();
    static final AtomicReference<TransportSecurity> LAST_TRANSPORT = new AtomicReference<>();

    /**
     * @param host the host of the fake database
     * @param password a credential of the fake database
     */
    record TestFields(@Nullable String host, @Nullable String password) {}

    @Override
    public String type() {
        return TYPE;
    }

    @Override
    public int mostValueBytes() {
        return MOST_VALUE_BYTES;
    }

    @Override
    public RepositoryStore createStore(Binder settings, TransportSecurity transport) {
        val fields = bind(settings, TestFields.class);
        if (FAILING_HOST.equals(required(fields.host(), "host"))) {
            throw new IllegalStateException(DRIVER_CREDENTIAL);
        }
        val store = new FakeDatabase().store();
        STORES.add(store);
        LAST_TRANSPORT.set(transport);
        return store;
    }
}
