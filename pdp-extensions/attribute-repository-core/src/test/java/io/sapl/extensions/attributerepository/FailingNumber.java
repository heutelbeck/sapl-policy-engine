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

import java.io.Serial;
import java.math.BigDecimal;

import io.sapl.api.model.NumberValue;
import io.sapl.api.model.Value;

/**
 * A number whose comparison and hash fail on the thread that runs them, as
 * those of a value nested beyond the stack do. A test hands it to a
 * repository to reach what the repository does when its own work fails on its
 * worker.
 */
final class FailingNumber extends BigDecimal {

    @Serial
    private static final long serialVersionUID = 1L;

    private FailingNumber() {
        super(1);
    }

    /** @return a value that fails when compared with another value or hashed */
    static Value failingValue() {
        return new NumberValue(new FailingNumber());
    }

    @Override
    public int compareTo(BigDecimal other) {
        throw new StackOverflowError();
    }

    @Override
    public BigDecimal stripTrailingZeros() {
        throw new StackOverflowError();
    }
}
