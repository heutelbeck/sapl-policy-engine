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
package io.sapl.ast;

import io.sapl.api.model.SourceLocation;
import lombok.NonNull;

import java.util.List;

/**
 * A single policy document.
 *
 * @param imports import statements, empty list if none
 * @param name the name of the policy
 * @param documentId the id of the document, derived from the name
 * @param outcome the effect the policy votes for
 * @param hasConstraints whether the policy has obligations, advice or a
 * transformation
 * @param effect PERMIT or DENY
 * @param body policy body with statements and source location
 * @param obligations obligation expressions, empty list if none
 * @param advice advice expressions, empty list if none
 * @param transformation transformation expression, or null if none
 * @param location source location
 */
public record Policy(
        @NonNull List<Import> imports,
        @NonNull String name,
        @NonNull String documentId,
        @NonNull Outcome outcome,
        boolean hasConstraints,
        @NonNull Effect effect,
        @NonNull PolicyBody body,
        @NonNull List<Expression> obligations,
        @NonNull List<Expression> advice,
        Expression transformation,
        @NonNull SourceLocation location) implements SaplDocument {

}
