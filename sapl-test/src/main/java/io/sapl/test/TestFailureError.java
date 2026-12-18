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
package io.sapl.test;

import io.sapl.api.SaplVersion;
import org.jspecify.annotations.Nullable;

import java.io.Serial;

/**
 * A failed test that carries why it failed as a {@link TestFailure}. The
 * message is the same failure as text, for a reader such as a JUnit report.
 */
public class TestFailureError extends AssertionError {

    @Serial
    private static final long serialVersionUID = SaplVersion.VERSION_UID;

    private final TestFailure failure;

    /**
     * @param message the failure as text
     * @param failure the failure as data
     * @param cause what caused the failure, null if nothing did
     */
    public TestFailureError(String message, TestFailure failure, @Nullable Throwable cause) {
        super(message, cause);
        this.failure = failure;
    }

    /**
     * @return why the test failed
     */
    public TestFailure failure() {
        return failure;
    }
}
