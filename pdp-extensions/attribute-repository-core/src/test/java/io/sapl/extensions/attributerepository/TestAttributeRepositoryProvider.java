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

import java.util.concurrent.atomic.AtomicReference;

import io.sapl.api.model.ObjectValue;
import lombok.val;

import static io.sapl.extensions.attributerepository.ProviderFields.requiredText;

/**
 * A provider of a fake database, registered for the tests. It requires the
 * setting {@code host} and remembers the last store it created. On the host
 * {@link #FAILING_HOST} it fails like a driver whose message carries a
 * credential.
 */
public class TestAttributeRepositoryProvider implements AttributeRepositoryProvider {

    static final String TYPE              = "test";
    static final String FAILING_HOST      = "failing";
    static final String DRIVER_CREDENTIAL = "password=secret";
    static final int    MOST_VALUE_BYTES  = 16 * 1024 * 1024;

    static final AtomicReference<FakeDatabase.Store> LAST_STORE = new AtomicReference<>();

    @Override
    public String type() {
        return TYPE;
    }

    @Override
    public int mostValueBytes() {
        return MOST_VALUE_BYTES;
    }

    @Override
    public RepositoryStore createStore(ObjectValue settings) {
        if (FAILING_HOST.equals(requiredText(settings, "host"))) {
            throw new IllegalStateException(DRIVER_CREDENTIAL);
        }
        val store = new FakeDatabase().store();
        LAST_STORE.set(store);
        return store;
    }
}
