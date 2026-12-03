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
package io.sapl.attributes.broker.repository;

import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.Value;
import lombok.NonNull;

/**
 * What a repository holds for a key.
 */
public sealed interface BindingStatus {

    /**
     * Returns the value a policy sees.
     *
     * @return the bound value, UNDEFINED for a key without a binding, or the
     * failure of a repository that cannot tell its bindings
     */
    Value value();

    /**
     * A value is bound to the key, also an explicit UNDEFINED.
     *
     * @param binding the binding
     */
    record Bound(@NonNull RepositoryBinding binding) implements BindingStatus {
        @Override
        public Value value() {
            return binding.value();
        }
    }

    /** No value is bound to the key. A policy sees UNDEFINED. */
    record Unbound() implements BindingStatus {
        @Override
        public Value value() {
            return Value.UNDEFINED;
        }
    }

    /**
     * The repository cannot tell its bindings. A policy sees the failure.
     *
     * @param failure why the bindings are unavailable
     */
    record Unavailable(@NonNull ErrorValue failure) implements BindingStatus {
        @Override
        public Value value() {
            return failure;
        }
    }
}
