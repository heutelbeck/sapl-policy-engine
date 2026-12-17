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
package io.sapl.api.coverage;

import io.sapl.api.pdp.Decision;

/**
 * A result that the coverage of a test run counts for a coverage item.
 * Expressions (enforced schemas, conditions, for-expressions) give
 * {@link #TRUE}, {@link #FALSE} or {@link #ERROR}. Documents (policies and
 * policy sets) give their decision. {@link #ERROR} and {@link #INDETERMINATE}
 * are counted, but an item never has to cover them.
 */
public enum CoverageResult {
    TRUE("true"),
    FALSE("false"),
    ERROR("error"),
    PERMIT("PERMIT"),
    DENY("DENY"),
    SUSPEND("SUSPEND"),
    NOT_APPLICABLE("NOT_APPLICABLE"),
    INDETERMINATE("INDETERMINATE");

    private final String label;

    CoverageResult(String label) {
        this.label = label;
    }

    /**
     * @return the result as a report shows it
     */
    public String label() {
        return label;
    }

    /**
     * @return whether the result is one of the effects a document can return
     */
    public boolean isEffect() {
        return this == PERMIT || this == DENY || this == SUSPEND;
    }

    /**
     * The result of an expression.
     *
     * @param value true or false
     * @return {@link #TRUE} or {@link #FALSE}
     */
    public static CoverageResult of(boolean value) {
        return value ? TRUE : FALSE;
    }

    /**
     * The result of a document.
     *
     * @param decision the decision of the document
     * @return the result of the same name
     */
    public static CoverageResult of(Decision decision) {
        return switch (decision) {
        case PERMIT         -> PERMIT;
        case DENY           -> DENY;
        case SUSPEND        -> SUSPEND;
        case NOT_APPLICABLE -> NOT_APPLICABLE;
        case INDETERMINATE  -> INDETERMINATE;
        };
    }
}
