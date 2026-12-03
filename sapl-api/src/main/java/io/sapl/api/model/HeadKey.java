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
package io.sapl.api.model;

import java.util.concurrent.atomic.AtomicLong;

import lombok.NonNull;

/**
 * Identifies one evaluation of one head attribute finder, written
 * {@code |<...>} in a policy.
 * <p>
 * The key is not the invocation of the attribute finder. A head attribute
 * finder looks its captured head value up before it evaluates its entity and
 * its arguments, so that nothing below it is evaluated once its value is
 * captured. The invocation is known only after that evaluation.
 * <p>
 * The id alone is not enough either. An each filter evaluates the same head
 * attribute finder once for every element, each time with another relative
 * value. The relative value and its location tell these evaluations apart.
 * Outside of such a construct no relative value is bound. The evaluation
 * context then carries {@link Value#UNDEFINED} for both, and so does the key.
 * This is unambiguous: a head attribute finder has one place in a document,
 * so it is either always or never evaluated with a relative value.
 *
 * @param id the id the compiler gave the head attribute finder, taken from
 * {@link #nextId()}
 * @param relativeValue the relative value {@code @} of the evaluation context
 * @param relativeLocation the relative location {@code #} of the evaluation
 * context
 *
 * @since 5.0.0
 */
public record HeadKey(long id, @NonNull Value relativeValue, @NonNull Value relativeLocation) {

    private static final AtomicLong IDS = new AtomicLong();

    /**
     * Returns an id no other head attribute finder of this process has. The
     * compiler takes one for each head attribute finder it compiles.
     *
     * @return the next unused id
     */
    public static long nextId() {
        return IDS.incrementAndGet();
    }

}
