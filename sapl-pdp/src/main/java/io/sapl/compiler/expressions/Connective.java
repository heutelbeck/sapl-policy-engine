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
package io.sapl.compiler.expressions;

import io.sapl.api.model.Value;

/**
 * Conjunction (AND) and disjunction (OR). One Boolean decides the result of
 * each alone, the other Boolean changes nothing.
 */
enum Connective {

    CONJUNCTION(Value.FALSE, Value.TRUE),
    DISJUNCTION(Value.TRUE, Value.FALSE);

    private final Value dominator;
    private final Value identity;

    Connective(Value dominator, Value identity) {
        this.dominator = dominator;
        this.identity  = identity;
    }

    /**
     * @return the Boolean that decides the result alone, whatever the other
     * operands are
     */
    Value dominator() {
        return dominator;
    }

    /**
     * @return the Boolean that changes nothing, which is the result when no
     * operand decides and none failed
     */
    Value identity() {
        return identity;
    }

}
