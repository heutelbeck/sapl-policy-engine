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

import java.util.List;
import java.util.Map;

import lombok.NonNull;

/**
 * The result of one evaluation pass of an expression that reads attributes,
 * against the snapshot of attribute values of an {@link EvaluationContext}.
 * <p>
 * {@code result} is the {@link Value} of the expression if every attribute it
 * needed had a value in the snapshot, and {@link Unbound} otherwise. An
 * expression that fails has an {@link ErrorValue} as its value.
 * <p>
 * {@code attributeDependencies} are all attribute reads the pass needed or touched,
 * each with the places in the document that read it, and the head
 * dependencies among them, see {@link AttributeDependencies}. They are the complete
 * picture of this pass, never a difference to an earlier one, and they are
 * complete whatever the result is: a failed and an unbound pass carry them as
 * well. The caller compares them with those of the pass before, subscribes
 * to what is new and releases what is gone. An expression whose parameters
 * changed can so need fewer attributes than before.
 *
 * @param result the value of the expression, or {@link Unbound} if an
 * attribute it needs has no value in the snapshot yet
 * @param attributeDependencies every attribute read of this pass, with the places that
 * read it
 *
 * @since 4.1.0
 */
public record StreamEvaluation(@NonNull StreamResult result, @NonNull AttributeDependencies attributeDependencies) {}
