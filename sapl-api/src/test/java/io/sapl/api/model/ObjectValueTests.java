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

import static org.assertj.core.api.Assertions.*;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import lombok.val;

@DisplayName("ObjectValue Tests")
class ObjectValueTests {

    @Nested
    @DisplayName("Builder")
    class BuilderTests {

        @Test
        @DisplayName("Empty builder returns EMPTY_OBJECT singleton")
        void whenEmptyBuilderThenReturnsEmptyObjectSingleton() {
            val result = ObjectValue.builder().build();

            assertThat(result).isSameAs(Value.EMPTY_OBJECT);
        }

        @Test
        @DisplayName("Builder put() chains fluently")
        void whenBuilderPutCalledThenChainsFluently() {
            val result = ObjectValue.builder().put("name", Value.of("Alice")).put("age", Value.of(30)).build();

            assertThat(result).hasSize(2).containsEntry("name", Value.of("Alice")).containsEntry("age", Value.of(30));
        }

        @Test
        @DisplayName("Builder putAll() works")
        void whenBuilderPutAllCalledThenAddsAllEntries() {
            val map    = Map.<String, Value>of("key1", Value.of("value1"), "key2", Value.of("value2"));
            val result = ObjectValue.builder().putAll(map).build();

            assertThat(result).hasSize(2).containsEntry("key1", Value.of("value1"));
        }

        @Test
        @DisplayName("Builder cannot be reused after build()")
        void whenBuilderReusedAfterBuildThenThrowsException() {
            val builder = ObjectValue.builder();
            val first   = builder.put("k1", Value.of(1)).build();

            assertThat(first).hasSize(1);
            val secondValue = Value.of(2);
            assertThatThrownBy(() -> builder.put("k2", secondValue)).isInstanceOf(IllegalStateException.class)
                    .hasMessage(ObjectValue.ERROR_BUILDER_ALREADY_USED);
        }

        @Test
        @DisplayName("Builder throws on put after build()")
        void whenPutCalledAfterBuildThenThrowsException() {
            val builder = ObjectValue.builder().put("key", Value.of("value"));
            builder.build();

            val newValue = Value.of("new");
            assertThatThrownBy(() -> builder.put("newKey", newValue)).isInstanceOf(IllegalStateException.class)
                    .hasMessage(ObjectValue.ERROR_BUILDER_ALREADY_USED);
        }

        @Test
        @DisplayName("Builder throws on putAll after build()")
        void whenPutAllCalledAfterBuildThenThrowsException() {
            val builder = ObjectValue.builder().put("key", Value.of("value"));
            builder.build();

            val moreEntries = Map.<String, Value>of("key2", Value.of("value2"));
            assertThatThrownBy(() -> builder.putAll(moreEntries)).isInstanceOf(IllegalStateException.class)
                    .hasMessage(ObjectValue.ERROR_BUILDER_ALREADY_USED);
        }

        @Test
        @DisplayName("Builder throws on multiple build() calls")
        void whenBuildCalledMultipleTimesThenThrowsException() {
            val builder = ObjectValue.builder().put("key", Value.of("value"));
            builder.build();

            assertThatThrownBy(builder::build).isInstanceOf(IllegalStateException.class)
                    .hasMessage(ObjectValue.ERROR_BUILDER_ALREADY_USED);
        }

        @Test
        @DisplayName("Builder with mixed types creates heterogeneous object")
        void whenBuilderWithMixedTypesThenCreatesHeterogeneousObject() {
            val result = ObjectValue.builder().put("number", Value.of(1)).put("text", Value.of("hello"))
                    .put("bool", Value.of(true)).put("null", Value.NULL).build();

            assertThat(result).satisfies(actual -> {
                assertThat(actual).hasSize(4);
                assertThat(actual.get("number")).isInstanceOf(NumberValue.class);
                assertThat(actual.get("text")).isInstanceOf(TextValue.class);
                assertThat(actual.get("bool")).isInstanceOf(BooleanValue.class);
                assertThat(actual.get("null")).isInstanceOf(NullValue.class);
            });
        }

        @Test
        @DisplayName("Builder chaining returns same instance")
        void whenBuilderChainedThenReturnsSameInstance() {
            val builder     = ObjectValue.builder();
            val afterPut    = builder.put("k1", Value.of(1));
            val afterPutAll = afterPut.putAll(Map.of("k2", Value.of(2)));

            assertThat(afterPut).isSameAs(builder);
            assertThat(afterPutAll).isSameAs(builder);
        }

        @Test
        @DisplayName("Builder putAll with empty map works")
        void whenBuilderPutAllWithEmptyMapThenWorks() {
            val result = ObjectValue.builder().putAll(Map.of()).build();

            assertThat(result).isEmpty();
        }
    }

    @Nested
    @DisplayName("Error-as-Value Pattern")
    class ErrorAsValueTests {

        @Test
        @DisplayName("get(null) returns ErrorValue")
        void whenGetNullThenReturnsErrorValue() {
            val obj    = ObjectValue.builder().put("key", Value.of(1)).build();
            val result = obj.get(null);

            assertThat(result).isEqualTo(Value.error(ObjectValue.ERROR_OBJECT_KEY_CANNOT_BE_NULL));
        }

        @Test
        @SuppressWarnings("unlikely-arg-type")
        @DisplayName("get(non-String) returns ErrorValue")
        void whenGetNonStringThenReturnsErrorValue() {
            val obj    = ObjectValue.builder().put("key", Value.of(1)).build();
            val result = obj.get(123);

            assertThat(result)
                    .isEqualTo(Value.error(ObjectValue.ERROR_INVALID_KEY_TYPE, Integer.class.getSimpleName()));
        }

        @Test
        @DisplayName("get(absent key) returns null")
        void whenGetAbsentKeyThenReturnsNull() {
            val obj    = ObjectValue.builder().put("key", Value.of(1)).build();
            val result = obj.get("absent");

            assertThat(result).isNull();
        }

        @Test
        @DisplayName("get(present key) returns value")
        void whenGetPresentKeyThenReturnsValue() {
            val obj    = ObjectValue.builder().put("key", Value.of(1)).build();
            val result = obj.get("key");

            assertThat(result).isEqualTo(Value.of(1));
        }

        @Test
        @DisplayName("getOrDefault(null) returns ErrorValue")
        void whenGetOrDefaultNullThenReturnsErrorValue() {
            val obj    = ObjectValue.builder().put("key", Value.of(1)).build();
            val result = obj.getOrDefault(null, Value.of(99));

            assertThat(result).isInstanceOf(ErrorValue.class);
        }

        @Test
        @DisplayName("getOrDefault(non-String) returns ErrorValue")
        void whenGetOrDefaultNonStringThenReturnsErrorValue() {
            val obj    = ObjectValue.builder().put("key", Value.of(1)).build();
            val result = obj.getOrDefault(123, Value.of(99));

            assertThat(result).isInstanceOf(ErrorValue.class);
        }

        @Test
        @DisplayName("getOrDefault(absent key) returns default")
        void whenGetOrDefaultAbsentKeyThenReturnsDefault() {
            val obj    = ObjectValue.builder().put("key", Value.of(1)).build();
            val result = obj.getOrDefault("absent", Value.of(99));

            assertThat(result).isEqualTo(Value.of(99));
        }

        @Test
        @DisplayName("getOrDefault(present key) returns value")
        void whenGetOrDefaultPresentKeyThenReturnsValue() {
            val obj    = ObjectValue.builder().put("key", Value.of(1)).build();
            val result = obj.getOrDefault("key", Value.of(99));

            assertThat(result).isEqualTo(Value.of(1));
        }

        @Test
        @DisplayName("getOrDefault(absent key, null default) returns UNDEFINED not null")
        void whenGetOrDefaultAbsentKeyWithNullDefaultThenReturnsUndefined() {
            val obj    = ObjectValue.builder().put("key", Value.of(1)).build();
            val result = obj.getOrDefault("absent", null);

            assertThat(result).isEqualTo(Value.UNDEFINED);
        }
    }

    @Nested
    @DisplayName("Map Contract")
    class MapContractTests {

        @Test
        @DisplayName("equals() accepts HashMap with same content")
        void whenEqualsComparedWithHashMapThenAcceptsIt() {
            val content     = Map.<String, Value>of("key", Value.of(1));
            val objectValue = ObjectValue.builder().put("key", Value.of(1)).build();
            val hashMap     = new HashMap<>(content);

            assertThat(objectValue).isEqualTo(hashMap);
            assertThat(hashMap).isEqualTo(objectValue);
        }

        @Test
        @DisplayName("equals() accepts Map.of() with same content")
        void whenEqualsComparedWithMapOfThenAcceptsIt() {
            val content     = Map.<String, Value>of("key", Value.of(1));
            val objectValue = ObjectValue.builder().put("key", Value.of(1)).build();

            assertThat(objectValue).isEqualTo(content);
            assertThat(content).isEqualTo(objectValue);
        }

        @Test
        @DisplayName("hashCode() matches HashMap hashCode")
        void whenHashCodeComputedThenMatchesHashMap() {
            val content     = Map.<String, Value>of("key", Value.of(1));
            val objectValue = ObjectValue.builder().put("key", Value.of(1)).build();
            val hashMap     = new HashMap<>(content);

            assertThat(objectValue).hasSameHashCodeAs(hashMap);
        }

        @Test
        @DisplayName("Can be used in HashSet with plain Maps")
        void whenUsedInHashSetThenWorksWithPlainMaps() {
            val set = new HashSet<>();
            set.add(Map.of("key", Value.of(1)));

            val objectValue = ObjectValue.builder().put("key", Value.of(1)).build();

            assertThat(set).contains(objectValue);
        }

        @Test
        @DisplayName("Can be used as HashMap key with plain Maps")
        void whenUsedAsHashMapKeyThenWorksWithPlainMaps() {
            val map = new HashMap<>();
            map.put(Map.of("key", Value.of(1)), "test");

            val objectValue = ObjectValue.builder().put("key", Value.of(1)).build();

            assertThat(map).containsEntry(objectValue, "test");
        }

        @Test
        @SuppressWarnings("unlikely-arg-type")
        @DisplayName("containsKey() returns false for non-String key")
        void whenContainsKeyWithNonStringThenReturnsFalse() {
            val obj = ObjectValue.builder().put("key", Value.of(1)).build();

            assertThat(obj).satisfies(actual -> {
                assertThat(actual.containsKey(123)).isFalse();
                assertThat(actual.containsKey(null)).isFalse();
            });
        }

        @Test
        @DisplayName("containsKey() returns true for present String key")
        void whenContainsKeyWithPresentKeyThenReturnsTrue() {
            val obj = ObjectValue.builder().put("key", Value.of(1)).build();

            assertThat(obj).containsKey("key");
        }

        @Test
        @DisplayName("containsKey() returns false for absent String key")
        void whenContainsKeyWithAbsentKeyThenReturnsFalse() {
            val obj = ObjectValue.builder().put("key", Value.of(1)).build();

            assertThat(obj).doesNotContainKey("absent");
        }
    }

    @Nested
    @DisplayName("Immutability")
    class ImmutabilityTests {

        @Test
        @DisplayName("put() throws UnsupportedOperationException")
        void whenPutCalledThenThrowsUnsupportedOperationException() {
            val obj      = ObjectValue.builder().put("key", Value.of(1)).build();
            val newValue = Value.of(2);

            assertThatThrownBy(() -> obj.put("newKey", newValue)).isInstanceOf(UnsupportedOperationException.class);
        }

        @Test
        @DisplayName("remove() throws UnsupportedOperationException")
        void whenRemoveCalledThenThrowsUnsupportedOperationException() {
            val obj = ObjectValue.builder().put("key", Value.of(1)).build();

            assertThatThrownBy(() -> obj.remove("key")).isInstanceOf(UnsupportedOperationException.class);
        }

        @Test
        @DisplayName("clear() throws UnsupportedOperationException")
        void whenClearCalledThenThrowsUnsupportedOperationException() {
            val obj = ObjectValue.builder().put("key", Value.of(1)).build();

            assertThatThrownBy(obj::clear).isInstanceOf(UnsupportedOperationException.class);
        }

        @Test
        @DisplayName("putAll() throws UnsupportedOperationException")
        void whenPutAllCalledThenThrowsUnsupportedOperationException() {
            val obj    = ObjectValue.builder().put("key", Value.of(1)).build();
            val newMap = Map.of("newKey", Value.of(2));

            assertThatThrownBy(() -> obj.putAll(newMap)).isInstanceOf(UnsupportedOperationException.class);
        }
    }

    @Nested
    @DisplayName("Map Operations")
    class MapOperationsTests {

        @Test
        @DisplayName("size() returns correct size")
        void whenSizeCalledThenReturnsCorrectSize() {
            val obj = ObjectValue.builder().put("k1", Value.of(1)).put("k2", Value.of(2)).build();

            assertThat(obj).hasSize(2);
        }

        @Test
        @DisplayName("isEmpty() returns true for empty object")
        void whenIsEmptyOnEmptyThenReturnsTrue() {
            val obj = ObjectValue.builder().build();

            assertThat(obj).isEmpty();
        }

        @Test
        @DisplayName("isEmpty() returns false for non-empty object")
        void whenIsEmptyOnNonEmptyThenReturnsFalse() {
            val obj = ObjectValue.builder().put("key", Value.of(1)).build();

            assertThat(obj).isNotEmpty();
        }

        @Test
        @DisplayName("containsValue() returns true for present value")
        void whenContainsValueForPresentThenReturnsTrue() {
            val obj = ObjectValue.builder().put("key", Value.of(1)).build();

            assertThat(obj).containsValue(Value.of(1));
        }

        @Test
        @DisplayName("containsValue() returns false for absent value")
        void whenContainsValueForAbsentThenReturnsFalse() {
            val obj = ObjectValue.builder().put("key", Value.of(1)).build();

            assertThat(obj.containsValue(Value.of(2))).isFalse();
        }

        @Test
        @DisplayName("keySet() returns all keys")
        void whenKeySetCalledThenReturnsAllKeys() {
            val obj = ObjectValue.builder().put("k1", Value.of(1)).put("k2", Value.of(2)).build();

            assertThat(obj.keySet()).containsExactlyInAnyOrder("k1", "k2");
        }

        @Test
        @DisplayName("values() returns all values")
        void whenValuesCalledThenReturnsAllValues() {
            val obj = ObjectValue.builder().put("k1", Value.of(1)).put("k2", Value.of(2)).build();

            assertThat(obj.values()).containsExactlyInAnyOrder(Value.of(1), Value.of(2));
        }

        @Test
        @DisplayName("entrySet() returns all entries")
        void whenEntrySetCalledThenReturnsAllEntries() {
            val obj = ObjectValue.builder().put("key", Value.of(1)).build();

            assertThat(obj.entrySet()).hasSize(1);
            Map.Entry<String, Value> entry = obj.entrySet().iterator().next();
            assertThat(entry).satisfies(actual -> {
                assertThat(actual.getKey()).isEqualTo("key");
                assertThat(actual.getValue()).isEqualTo(Value.of(1));
            });
        }
    }

    @Nested
    @DisplayName("Equals and HashCode")
    class EqualsHashCodeTests {

        @Test
        @DisplayName("equals() is reflexive")
        void whenEqualsCheckedThenIsReflexive() {
            val obj = ObjectValue.builder().put("key", Value.of(1)).build();

            assertThat(obj).isEqualTo(obj);
        }

        @Test
        @DisplayName("equals() is symmetric")
        void whenEqualsCheckedThenIsSymmetric() {
            val obj1 = ObjectValue.builder().put("key", Value.of(1)).build();
            val obj2 = ObjectValue.builder().put("key", Value.of(1)).build();

            assertThat(obj1).isEqualTo(obj2).hasSameHashCodeAs(obj2);
            assertThat(obj2).isEqualTo(obj1).hasSameHashCodeAs(obj1);
        }

        @Test
        @DisplayName("equals() is transitive")
        void whenEqualsCheckedThenIsTransitive() {
            val obj1 = ObjectValue.builder().put("key", Value.of(1)).build();
            val obj2 = ObjectValue.builder().put("key", Value.of(1)).build();
            val obj3 = ObjectValue.builder().put("key", Value.of(1)).build();

            assertThat(obj1).isEqualTo(obj2).hasSameHashCodeAs(obj2);
            assertThat(obj2).isEqualTo(obj3).hasSameHashCodeAs(obj3);
            assertThat(obj1).isEqualTo(obj3).hasSameHashCodeAs(obj3);
        }

        @Test
        @DisplayName("hashCode() is consistent with equals()")
        void whenHashCodeComputedThenConsistentWithEquals() {
            val obj1 = ObjectValue.builder().put("key", Value.of(1)).build();
            val obj2 = ObjectValue.builder().put("key", Value.of(1)).build();

            assertThat(obj1).isEqualTo(obj2).hasSameHashCodeAs(obj2);
        }

        @Test
        @DisplayName("equals() returns false for different content")
        void whenEqualsComparedWithDifferentContentThenReturnsFalse() {
            val obj1 = ObjectValue.builder().put("key", Value.of(1)).build();
            val obj2 = ObjectValue.builder().put("key", Value.of(2)).build();

            assertThat(obj1).isNotEqualTo(obj2);
        }

        @Test
        @DisplayName("equals() returns false for different keys")
        void whenEqualsComparedWithDifferentKeysThenReturnsFalse() {
            val obj1 = ObjectValue.builder().put("key1", Value.of(1)).build();
            val obj2 = ObjectValue.builder().put("key2", Value.of(1)).build();

            assertThat(obj1).isNotEqualTo(obj2);
        }

        @Test
        @DisplayName("equals() returns false for null")
        void whenEqualsComparedWithNullThenReturnsFalse() {
            val obj = ObjectValue.builder().put("key", Value.of(1)).build();

            assertThat(obj).isNotEqualTo(null);
        }

        @Test
        @DisplayName("equals() returns false for non-Map object")
        void whenEqualsComparedWithNonMapThenReturnsFalse() {
            val obj = ObjectValue.builder().put("key", Value.of(1)).build();

            assertThat(obj).isNotEqualTo("not a map");
        }
    }

    @Nested
    @DisplayName("ToString")
    class ToStringTests {

        @Test
        @DisplayName("toString() shows content")
        void whenToStringThenShowsContent() {
            val obj    = ObjectValue.builder().put("name", Value.of("Alice")).build();
            val result = obj.toString();

            assertThat(result).contains("name", "Alice").startsWith("{").endsWith("}");
        }

        @Test
        @DisplayName("toString() for empty shows {}")
        void whenToStringOnEmptyThenShowsBraces() {
            val obj = ObjectValue.builder().build();

            assertThat(obj).hasToString("{}");
        }

        @Test
        @DisplayName("toString() with nested objects shows structure")
        void whenToStringWithNestedObjectsThenShowsStructure() {
            val inner = ObjectValue.builder().put("a", Value.of(1)).put("b", Value.of(2)).build();
            val outer = ObjectValue.builder().put("inner", inner).put("c", Value.of(3)).build();

            val result = outer.toString();

            assertThat(result).contains("inner", "c").startsWith("{").endsWith("}");
        }

        @Test
        @DisplayName("toString() handles all value types")
        void whenToStringWithMixedTypesThenHandlesAllTypes() {
            val obj = ObjectValue.builder().put("number", Value.of(1)).put("text", Value.of("hello"))
                    .put("bool", Value.of(true)).put("null", Value.NULL).put("undefined", Value.UNDEFINED)
                    .put("error", Value.error("test")).build();

            val result = obj.toString();

            assertThat(result).contains("number").contains("text").contains("bool").contains("null")
                    .contains("undefined").contains("error");
        }
    }

    @Nested
    @DisplayName("Edge Cases")
    class EdgeCasesTests {

        @Test
        @DisplayName("Empty keySet iteration")
        void whenIteratingEmptyKeySetThenNoElementsVisited() {
            val empty = ObjectValue.builder().build();

            assertThat(empty.keySet()).isEmpty();
        }

        @Test
        @DisplayName("Empty values iteration")
        void whenIteratingEmptyValuesThenNoElementsVisited() {
            val empty = ObjectValue.builder().build();

            assertThat(empty.values()).isEmpty();
        }

        @Test
        @DisplayName("Empty entrySet iteration")
        void whenIteratingEmptyEntrySetThenNoElementsVisited() {
            val empty = ObjectValue.builder().build();

            assertThat(empty.entrySet()).isEmpty();
        }

        @Test
        @DisplayName("forEach on empty object")
        void whenForEachOnEmptyThenNoElementsVisited() {
            val empty   = ObjectValue.builder().build();
            val visited = new ArrayList<>();

            empty.forEach((k, v) -> visited.add(k));

            assertThat(visited).isEmpty();
        }

        @Test
        @DisplayName("get() on empty object returns null")
        void whenGetOnEmptyThenReturnsNull() {
            val empty = ObjectValue.builder().build();

            assertThat(empty.get("anything")).isNull();
        }

        @Test
        @DisplayName("getOrDefault() on empty object returns default")
        void whenGetOrDefaultOnEmptyThenReturnsDefault() {
            val empty        = ObjectValue.builder().build();
            val defaultValue = Value.of(999);

            val result = empty.getOrDefault("anything", defaultValue);

            assertThat(result).isEqualTo(defaultValue);
        }
    }

    @Nested
    @DisplayName("Pattern Matching")
    class PatternMatchingTests {

        @Test
        @DisplayName("Pattern matching for resource access control")
        void whenPatternMatchingForResourceAccessThenGrantsCorrectAccess() {
            val resourceData = Value.ofObject(Map.of("resourceId", Value.of("doc-123"), "owner", Value.of("alice")));

            val decision = switch (resourceData) {
            case ObjectValue obj when obj.get("owner") instanceof TextValue(String owner) && "alice".equals(owner) ->
                "Access granted to owner";
            case ObjectValue obj when obj.containsKey("resourceId")                                                ->
                "Read-only access";
            case ObjectValue ignored                                                                               ->
                "No access";
            };

            assertThat(decision).isEqualTo("Access granted to owner");
        }

        @Test
        @DisplayName("Pattern matching with null handling")
        void whenPatternMatchingWithNullHandlingThenDetectsNull() {
            val userData = Value.ofObject(Map.of("username", Value.of("bob"), "email", Value.NULL));

            boolean hasEmail = switch (userData) {
            case ObjectValue obj -> {
                val email = obj.get("email");
                yield !(email instanceof NullValue);
            }
            };

            assertThat(hasEmail).isFalse();
        }
    }
}
