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
package io.sapl.compiler.pdp;

import io.sapl.api.pdp.configuration.CombiningAlgorithm;
import io.sapl.api.shared.BlankText;
import io.sapl.ast.Outcome;
import io.sapl.ast.VoterMetadata;
import lombok.NonNull;

import static java.util.Objects.requireNonNull;

public record PdpVoterMetadata(
        @NonNull String name,
        @NonNull String pdpId,
        @NonNull String configurationId,
        CombiningAlgorithm combiningAlgorithm,
        @NonNull Outcome outcome,
        boolean hasConstraints) implements VoterMetadata {

    static final String ERROR_CONFIGURATION_ID_BLANK = "A voter requires a non-blank configurationId.";

    public PdpVoterMetadata {
        requireNonNull(configurationId, ERROR_CONFIGURATION_ID_BLANK);
        if (BlankText.isBlank(configurationId)) {
            throw new IllegalArgumentException(ERROR_CONFIGURATION_ID_BLANK);
        }
    }
}
