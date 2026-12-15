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
package io.sapl.schema;

import static io.sapl.schema.SchemaLiterals.isNotComparable;

import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

import org.jspecify.annotations.Nullable;

import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import lombok.val;

/**
 * A resolved anyOf or oneOf. Its members have disjoint kinds, so the kind of
 * a value selects at most one of them. Several members that allow objects are
 * the exception. They are told apart by the tag field: a field that each of
 * them requires and gives a different const, the tag value.
 *
 * @param schemaPointer the pointer of the keyword
 * @param memberByKind the member node for each kind that selects one
 * @param tagFieldName the name of the tag field, or null if at most one member
 * allows objects
 * @param memberByTagValueId the member node for the literal identifier of each
 * tag value
 */
record Union(
        Pointer schemaPointer,
        Map<Kind, Integer> memberByKind,
        @Nullable String tagFieldName,
        Map<Integer, Integer> memberByTagValueId) {
    /** No member allows the value. */
    static final int NO_MEMBER = -1;

    /**
     * The tag value of the object cannot be compared, because it holds a
     * non-JSON value or lies too deep. The validator reports that when it
     * visits the tag field.
     */
    static final int TAG_UNAVAILABLE = -2;

    /** @return the nodes of all members that a value can select */
    Set<Integer> memberNodes() {
        val memberNodes = new LinkedHashSet<Integer>(memberByKind.values());
        memberNodes.addAll(memberByTagValueId.values());
        return memberNodes;
    }

    /** @return the node of the member the value selects, NO_MEMBER or TAG_UNAVAILABLE */
    int selectMemberNode(Kind kind, Value value, SchemaLiterals.Lookup literals, int remainingLevels) {
        if (tagFieldName == null || !(value instanceof ObjectValue object)) {
            return memberByKind.getOrDefault(kind, NO_MEMBER);
        }
        val tagValue = object.get(tagFieldName);
        if (tagValue == null) {
            // A tag field that holds Java null is there, but it holds no JSON value.
            return object.containsKey(tagFieldName) ? TAG_UNAVAILABLE : NO_MEMBER;
        }
        val tagValueId = literals.findLiteralId(tagValue, remainingLevels - 1);
        if (isNotComparable(tagValueId)) {
            return TAG_UNAVAILABLE;
        }
        return memberByTagValueId.getOrDefault(tagValueId, NO_MEMBER);
    }
}
