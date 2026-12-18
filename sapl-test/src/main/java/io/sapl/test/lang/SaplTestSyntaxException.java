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
package io.sapl.test.lang;

import io.sapl.api.SaplVersion;
import io.sapl.test.TestFailure.SyntaxDiagnostic;
import org.jspecify.annotations.Nullable;

import java.io.Serial;
import java.util.List;

/**
 * A SAPL test definition is not valid SAPLtest. It carries each syntax error
 * with its position.
 */
public class SaplTestSyntaxException extends SaplTestException {
    @Serial
    private static final long serialVersionUID = SaplVersion.VERSION_UID;

    private final List<SyntaxDiagnostic> diagnostics;

    /**
     * @param message the syntax errors as text
     * @param diagnostics the syntax errors
     * @param cause what caused the error, null if nothing did
     */
    public SaplTestSyntaxException(String message, List<SyntaxDiagnostic> diagnostics, @Nullable Throwable cause) {
        super(message, cause);
        this.diagnostics = List.copyOf(diagnostics);
    }

    /**
     * @return the syntax errors
     */
    public List<SyntaxDiagnostic> diagnostics() {
        return diagnostics;
    }
}
