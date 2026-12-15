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
package io.sapl.schema;

import org.jspecify.annotations.Nullable;

/**
 * One validation error: a place in the value that the schema does not allow.
 *
 * @param valuePointer JSON Pointer of the place in the value
 * @param schemaPointer JSON Pointer of the keyword that the value violates,
 * in the schema or in the variable schema that holds the keyword
 * @param reason the validation reason
 * @param variable name of the variable whose schema holds the keyword, or
 * null if the schema holds it
 * @param referencePointer JSON Pointer of the first reference in the schema
 * that led to that variable schema, or null if the schema holds the keyword.
 * A variable schema that is referenced more than once is reported with its
 * first reference, whichever reference the value came through. The first
 * reference is the one nearest to the root of the schema, and of several
 * equally near ones the one that comes first in schema order.
 */
public record ValidationError(
        String valuePointer,
        String schemaPointer,
        ValidationReason reason,
        @Nullable String variable,
        @Nullable String referencePointer) {}
