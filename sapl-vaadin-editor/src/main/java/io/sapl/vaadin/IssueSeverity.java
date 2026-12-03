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
package io.sapl.vaadin;

/**
 * Severity levels for validation issues in the editor.
 */
public enum IssueSeverity {

    /**
     * Error level, which indicates a problem that prevents correct execution.
     */
    ERROR,

    /**
     * Warning level, which indicates a potential problem.
     */
    WARNING,

    /**
     * Info level for an informational message.
     */
    INFO,

    /**
     * Hint level for a suggestion for improvement.
     */
    HINT,

    /**
     * Ignored level for an issue that can be ignored.
     */
    IGNORE
}
