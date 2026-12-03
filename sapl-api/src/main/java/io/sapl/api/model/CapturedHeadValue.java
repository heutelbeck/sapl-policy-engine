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
package io.sapl.api.model;

import io.sapl.api.attributes.AttributeFinderInvocation;

import lombok.NonNull;

/**
 * The first value of a head attribute finder, kept for as long as its
 * authorization subscription lasts.
 *
 * @param invocation the attribute dependency the value was captured for. A head
 * attribute finder that returns its captured head value does not evaluate its
 * entity and arguments, so the dependency is kept here for the trace of the
 * decision
 * @param binding the captured value and when it was emitted
 *
 * @since 5.0.0
 */
public record CapturedHeadValue(@NonNull AttributeFinderInvocation invocation, @NonNull AttributeBinding binding) {}
