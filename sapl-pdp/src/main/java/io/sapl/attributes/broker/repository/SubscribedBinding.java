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

import lombok.NonNull;

/**
 * The binding of a key at the time it was subscribed.
 *
 * @param sequence the number of the last update of the observation before the
 * key was subscribed. The binding holds once every update up to this number is
 * applied.
 * @param status what the repository holds for the key
 */
public record SubscribedBinding(long sequence, @NonNull BindingStatus status) {}
