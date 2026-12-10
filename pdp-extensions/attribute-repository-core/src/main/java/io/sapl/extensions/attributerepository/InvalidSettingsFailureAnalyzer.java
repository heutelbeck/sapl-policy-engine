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
package io.sapl.extensions.attributerepository;

import org.jspecify.annotations.NonNull;
import org.springframework.boot.diagnostics.AbstractFailureAnalyzer;
import org.springframework.boot.diagnostics.FailureAnalysis;

/**
 * Tells invalid settings of the attribute repositories at the start of an
 * application as a description and an action. The description names the
 * instance and the field, but never a value of a field.
 */
class InvalidSettingsFailureAnalyzer extends AbstractFailureAnalyzer<InvalidSettingsException> {

    static final String ACTION_CORRECT_SETTINGS = "Correct the settings of the attribute repositories.";

    @Override
    protected @NonNull FailureAnalysis analyze(@NonNull Throwable rootFailure,
            @NonNull InvalidSettingsException cause) {
        return new FailureAnalysis(cause.getMessage(), ACTION_CORRECT_SETTINGS, cause);
    }
}
