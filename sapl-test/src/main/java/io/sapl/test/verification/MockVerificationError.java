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
package io.sapl.test.verification;

import io.sapl.api.SaplVersion;
import io.sapl.api.model.SourceLocation;
import io.sapl.test.TestFailure.VerificationFailure;
import io.sapl.test.TestFailureError;
import org.jspecify.annotations.Nullable;

import java.io.Serial;

/**
 * A function or attribute was not invoked as often as a verification
 * expects.
 */
public class MockVerificationError extends TestFailureError {
    @Serial
    private static final long serialVersionUID = SaplVersion.VERSION_UID;

    private final VerificationFailure verification;

    /**
     * @param message the failure as text
     * @param verification the failure as data
     */
    public MockVerificationError(String message, VerificationFailure verification) {
        this(message, verification, null);
    }

    /**
     * The same failure at the place the verification is written.
     *
     * @param original the failure without its place
     * @param location where the verification is written
     */
    public MockVerificationError(MockVerificationError original, SourceLocation location) {
        this(original.getMessage(),
                new VerificationFailure(original.verification.target(), original.verification.name(),
                        original.verification.expected(), original.verification.invocations(), location),
                original);
    }

    private MockVerificationError(String message, VerificationFailure verification, @Nullable Throwable cause) {
        super(message, verification, cause);
        this.verification = verification;
    }
}
