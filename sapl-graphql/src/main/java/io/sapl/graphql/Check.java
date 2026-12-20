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
package io.sapl.graphql;

import io.sapl.api.model.ErrorValue;

import static io.sapl.api.model.Value.error;

/** Retains the first failure. Readers stop consuming input after rejection. */
final class Check {
    static final String ERROR_DIRECTIVE   = "A GraphQL directive is used incorrectly.";
    static final String ERROR_DUPLICATE   = "GraphQL names must be unique in this scope.";
    static final String ERROR_FIELD       = "A GraphQL field selection is invalid or conflicts with another selection.";
    static final String ERROR_FRAGMENT    = "A GraphQL fragment is invalid or unused.";
    static final String ERROR_INPUT       = "A GraphQL argument or input value is invalid.";
    static final String ERROR_LIMIT       = "GraphQL inspection exceeds a resource limit.";
    static final String ERROR_NUMBER      = "A GraphQL number is outside the supported range.";
    static final String ERROR_OPERATION   = "The GraphQL operation is invalid.";
    static final String ERROR_SCHEMA      = "The GraphQL schema is invalid.";
    static final String ERROR_SYNTAX      = "The GraphQL document has invalid syntax.";
    static final String ERROR_UNSUPPORTED = "The GraphQL document uses an unsupported construct.";
    static final String ERROR_VARIABLE    = "A GraphQL variable definition or use is invalid.";
    static final String ERROR_WEIGHTS     = "The GraphQL field weights are invalid.";

    private static final int MAX_WORK = 200_000;
    private String           failure;
    private int              work;

    boolean charge(int count) {
        if (!ok())
            return false;
        work += count;
        return require(work <= MAX_WORK, ERROR_LIMIT);
    }

    int work() {
        return work;
    }

    boolean require(boolean valid, String message) {
        if (!valid && failure == null)
            failure = message;
        return ok();
    }

    boolean ok() {
        return failure == null;
    }

    ErrorValue failure() {
        return error(failure);
    }
}
