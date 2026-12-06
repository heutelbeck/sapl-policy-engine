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
package io.sapl.attributes.repository;

import java.io.Serial;

/**
 * Thrown by an {@link AttributeRepositoryReader} that cannot read, for example
 * because the repository is closed or its database cannot be reached.
 *
 * @since 5.0.0
 */
public class AttributeRepositoryUnavailableException extends RuntimeException {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * @param message why the repository cannot read
     */
    public AttributeRepositoryUnavailableException(String message) {
        super(message);
    }

    /**
     * @param message why the repository cannot read
     * @param cause the failure that kept the repository from reading
     */
    public AttributeRepositoryUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
