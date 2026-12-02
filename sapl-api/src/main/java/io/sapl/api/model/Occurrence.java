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
 * A place in a document that reads an attribute. The attribute dependencies
 * of a {@link StreamEvaluation} list the occurrences of each attribute read
 * under its {@link AttributeFinderInvocation}. One attribute read has several
 * occurrences when a document reads the same attribute more than once. An
 * occurrence carries only the source position, which serves traces and
 * coverage reports. Whether a read follows the attribute or takes only its
 * first value is part of the {@link AttributeFinderInvocation}.
 *
 * @param location where the attribute is read
 *
 * @since 4.1.0
 */
public record Occurrence(@NonNull SourceLocation location) {}
