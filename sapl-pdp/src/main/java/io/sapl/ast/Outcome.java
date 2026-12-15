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
package io.sapl.ast;

import io.sapl.api.pdp.configuration.CombiningAlgorithm.DefaultDecision;
import lombok.val;

/**
 * The set of effects a vote may carry. Each constant is the union of one or
 * more {@link Effect} values, encoded as a bitmask over
 * {@code Effect.ordinal()}
 * positions. Combining two outcomes is bitwise OR over the masks, resolved
 * to the corresponding constant via a precomputed cache. This keeps combine
 * branch-free and allocation-free in hot paths.
 */
public enum Outcome {
    /** Only deny. */
    DENY(0b001),
    /** Only permit. */
    PERMIT(0b010),
    /** Only suspend. */
    SUSPEND(0b100),
    /** Permit or deny. */
    PERMIT_OR_DENY(0b011),
    /** Deny or suspend. */
    DENY_OR_SUSPEND(0b101),
    /** Permit or suspend. */
    PERMIT_OR_SUSPEND(0b110),
    /** Any of the three effects. */
    PERMIT_OR_DENY_OR_SUSPEND(0b111);

    private final int mask;

    private static final Outcome[] BY_MASK = new Outcome[8];

    static {
        for (Outcome o : values()) {
            BY_MASK[o.mask] = o;
        }
    }

    Outcome(int mask) {
        this.mask = mask;
    }

    /**
     * Returns the union of two outcomes, allocation-free via a static lookup
     * table indexed by the OR of the input masks.
     *
     * @param a the first outcome
     * @param b the second outcome
     * @return the outcome carrying the union of both effect sets
     */
    public static Outcome combine(Outcome a, Outcome b) {
        return BY_MASK[a.mask | b.mask];
    }

    /**
     * Computes the union of the potential effects of a default decision and a
     * sequence of member outcomes. A concrete default decision contributes its
     * single effect, ABSTAIN contributes nothing. With no contributions at all
     * the full effect set is returned as the conservative fallback, so that a
     * failed vote of unknown potential counts as one that could have had every
     * effect.
     *
     * @param defaultDecision the default decision contributing its effect
     * @param outcomes the member outcomes folded into the union
     * @return the outcome carrying the union of all contributed effect sets
     */
    public static Outcome union(DefaultDecision defaultDecision, Iterable<Outcome> outcomes) {
        var union = switch (defaultDecision) {
        case ABSTAIN -> null;
        case DENY    -> DENY;
        case PERMIT  -> PERMIT;
        case SUSPEND -> SUSPEND;
        };
        for (val outcome : outcomes) {
            union = union == null ? outcome : combine(union, outcome);
        }
        return union == null ? PERMIT_OR_DENY_OR_SUSPEND : union;
    }

    /**
     * Tests whether this outcome includes the given effect.
     *
     * @param effect the effect to test for
     * @return true if this outcome carries the effect
     */
    public boolean contains(Effect effect) {
        return (mask & (1 << effect.ordinal())) != 0;
    }

    /**
     * Tests whether this outcome carries more than one effect, i.e. represents
     * disagreement that no further single-effect contribution can collapse.
     *
     * @return true if the outcome's effect set has cardinality &gt; 1
     */
    public boolean isAmbiguous() {
        return Integer.bitCount(mask) > 1;
    }
}
