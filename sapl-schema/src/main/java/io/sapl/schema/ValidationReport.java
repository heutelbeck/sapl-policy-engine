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

import java.util.List;

/**
 * The validation errors found in a value, up to the error limit.
 *
 * @param errors the validation errors in the order the value was walked
 * @param isTruncated whether the error limit left validation errors out
 */
public record ValidationReport(List<ValidationError> errors, boolean isTruncated) {
    /**
     * Takes an immutable copy.
     *
     * @param errors the validation errors in the order the value was walked
     * @param isTruncated whether the error limit left validation errors out
     * @throws NullPointerException if the list or an entry is null
     */
    public ValidationReport {
        errors = List.copyOf(errors);
    }

    /**
     * Tells whether the value is valid, also when the error limit is zero.
     *
     * @return whether the value is valid
     */
    public boolean isValid() {
        return errors.isEmpty() && !isTruncated;
    }
}
