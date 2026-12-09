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
package io.sapl.pdp.configuration;

import org.jspecify.annotations.Nullable;

/**
 * Resolves the name of the attribute repository instance of a PDP
 * configuration before the configuration is compiled. The resolved name is a
 * constant of every compiled attribute of the configuration and travels in
 * its attribute finder invocations. A configuration whose name is refused is
 * rejected, so the configuration before stays active.
 */
public interface AttributeRepositoryNameResolver {

    /**
     * Resolves the name a PDP configuration gives.
     *
     * @param pdpId the PDP id of the configuration
     * @param attributeRepository the name the configuration gives in the field
     * {@code attributeRepository} of {@code pdp.json}, or {@code null} if it
     * gives none
     * @return the name the configuration is compiled with, or why the
     * configuration cannot be accepted
     */
    Resolution resolve(String pdpId, @Nullable String attributeRepository);

    /** The answer of a resolver. */
    sealed interface Resolution {

        /**
         * The configuration is accepted.
         *
         * @param attributeRepository the name of the attribute repository
         * instance the configuration is compiled with, or {@code null} for a
         * PDP that has one attribute repository and no instances
         */
        record Resolved(@Nullable String attributeRepository) implements Resolution {

            static final String ERROR_NAME_BLANK = "A resolved name of an attribute repository instance must not be blank.";

            /**
             * @throws IllegalArgumentException if the name is given and blank
             */
            public Resolved {
                if (attributeRepository != null && attributeRepository.isBlank()) {
                    throw new IllegalArgumentException(ERROR_NAME_BLANK);
                }
            }
        }

        /**
         * The configuration is rejected.
         *
         * @param reason why the configuration cannot be accepted
         */
        record Refused(String reason) implements Resolution {

            static final String ERROR_REASON_REQUIRED = "A refused name of an attribute repository instance requires a nonblank reason.";

            /**
             * @throws IllegalArgumentException if the reason is null or blank
             */
            public Refused {
                if (reason == null || reason.isBlank()) {
                    throw new IllegalArgumentException(ERROR_REASON_REQUIRED);
                }
            }
        }
    }
}
