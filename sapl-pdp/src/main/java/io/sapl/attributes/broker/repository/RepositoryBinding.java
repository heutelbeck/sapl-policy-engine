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

import io.sapl.api.model.Value;
import lombok.NonNull;

/**
 * One binding of a value to a key. Its generation stays the same through
 * transactions that change other keys, and it changes when the key is bound
 * again, also to an equal value. So a renewal can be told from a change
 * elsewhere. The generation is neither a timestamp nor the end of the binding.
 *
 * @param generation tells this binding from an earlier one of the same key
 * @param value the value a policy sees, including SAPL null
 */
public record RepositoryBinding(long generation, @NonNull Value value) {}
