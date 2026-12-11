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
    @DisplayName("Equals and HashCode")
    class EqualsHashCodeTests {

        @Test
        @DisplayName("equals() and hashCode() compare by content")
        void whenComparedThenEqualityAndHashCodeFollowContent() {
            val obj1         = ObjectValue.builder().put("key", Value.of(1)).build();
            val obj2         = ObjectValue.builder().put("key", Value.of(1)).build();
            val obj3         = ObjectValue.builder().put("key", Value.of(1)).build();
            val otherContent = ObjectValue.builder().put("key", Value.of(2)).build();
            val firstKey     = ObjectValue.builder().put("key1", Value.of(1)).build();
            val secondKey    = ObjectValue.builder().put("key2", Value.of(1)).build();

            assertThat(obj1).isEqualTo(obj1).isEqualTo(obj2).isEqualTo(obj3).hasSameHashCodeAs(obj2)
                    .hasSameHashCodeAs(obj3).isNotEqualTo(otherContent).isNotEqualTo(null).isNotEqualTo("not a map");
            assertThat(obj2).isEqualTo(obj1).isEqualTo(obj3).hasSameHashCodeAs(obj1).hasSameHashCodeAs(obj3);
            assertThat(firstKey).isNotEqualTo(secondKey);
        }
    }
}
