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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import lombok.val;

@DisplayName("ArrayValue Tests")
class ArrayValueTests {

    @Test
    @DisplayName("Constructor with array creates immutable list")
    void whenConstructedWithArrayThenCreatesImmutableList() {
        val values = new Value[] { Value.of(1), Value.of(2), Value.of(3) };
        val array  = new ArrayValue(values);

        assertThat(array).hasSize(3).containsExactly(Value.of(1), Value.of(2), Value.of(3));
    }

    @Test
    @DisplayName("Constructor with null throws NullPointerException")
    void whenConstructedWithNullThenThrowsNullPointerException() {
        assertThatThrownBy(() -> new ArrayValue((Value[]) null)).isInstanceOf(NullPointerException.class);
    }

    @Nested
    @DisplayName("Builder")
    class BuilderTests {

        @Test
        @DisplayName("Empty builder returns EMPTY_ARRAY singleton")
        void whenEmptyBuilderThenReturnsEmptyArraySingleton() {
            val result = ArrayValue.builder().build();

            assertThat(result).isSameAs(Value.EMPTY_ARRAY);
        }

        @ParameterizedTest(name = "Builder {0}")
        @MethodSource("io.sapl.api.model.ArrayValueTests#provideBuilderCases")
        @DisplayName("Builder methods chain fluently")
        void whenBuilderMethodsCalledThenChainFluently(String description, Iterable<Value> expected) {
            ArrayValue result;

            switch (description) {
            case "add()"              ->
                result = ArrayValue.builder().add(Value.of(1)).add(Value.of(2)).add(Value.of(3)).build();
            case "addAll(varargs)"    ->
                result = ArrayValue.builder().addAll(Value.of(1), Value.of(2), Value.of(3)).build();
            case "addAll(collection)" ->
                result = ArrayValue.builder().addAll(List.of(Value.of(1), Value.of(2), Value.of(3))).build();
            default                   -> throw new IllegalArgumentException("Unknown case: " + description);
            }

            assertThat(result).containsExactlyElementsOf(expected);
        }

        @Test
        @DisplayName("Builder cannot be reused after build()")
        void whenBuilderReusedThenThrowsIllegalStateException() {
            val builder = ArrayValue.builder();
            val first   = builder.add(Value.of(1)).build();

            assertThat(first).hasSize(1);
            val secondValue = Value.of(2);
            assertThatThrownBy(() -> builder.add(secondValue)).isInstanceOf(IllegalStateException.class)
                    .hasMessage(ArrayValue.ERROR_BUILDER_ALREADY_USED);
        }

        @Test
        @DisplayName("Builder throws on add after build()")
        void whenAddCalledAfterBuildThenThrowsIllegalStateException() {
            val builder = ArrayValue.builder().add(Value.of("first"));
            builder.build();

            val additionalValue = Value.of("second");
            assertThatThrownBy(() -> builder.add(additionalValue)).isInstanceOf(IllegalStateException.class)
                    .hasMessage(ArrayValue.ERROR_BUILDER_ALREADY_USED);
        }

        @Test
        @DisplayName("Builder throws on addAll(varargs) after build()")
        void whenAddAllVarargsCalledAfterBuildThenThrowsIllegalStateException() {
            val builder = ArrayValue.builder().add(Value.of("first"));
            builder.build();

            val value1 = Value.of("second");
            val value2 = Value.of("third");
            assertThatThrownBy(() -> builder.addAll(value1, value2)).isInstanceOf(IllegalStateException.class)
                    .hasMessage(ArrayValue.ERROR_BUILDER_ALREADY_USED);
        }

        @Test
        @DisplayName("Builder throws on addAll(collection) after build()")
        void whenAddAllCollectionCalledAfterBuildThenThrowsIllegalStateException() {
            val builder = ArrayValue.builder().add(Value.of("first"));
            builder.build();

            val moreValues = List.of(Value.of("second"), Value.of("third"));
            assertThatThrownBy(() -> builder.addAll(moreValues)).isInstanceOf(IllegalStateException.class)
                    .hasMessage(ArrayValue.ERROR_BUILDER_ALREADY_USED);
        }

        @Test
        @DisplayName("Builder throws on multiple build() calls")
        void whenBuildCalledMultipleTimesThenThrowsIllegalStateException() {
            val builder = ArrayValue.builder().add(Value.of("element"));
            builder.build();

            assertThatThrownBy(builder::build).isInstanceOf(IllegalStateException.class)
                    .hasMessage(ArrayValue.ERROR_BUILDER_ALREADY_USED);
        }
    }

    @Nested
    @DisplayName("Error-as-Value Pattern")
    class ErrorAsValueTests {

        @Test
        @DisplayName("get() out of bounds returns ErrorValue")
        void whenGetOutOfBoundsThenReturnsErrorValue() {
            val array  = ArrayValue.builder().add(Value.of(1)).build();
            val result = array.get(10);

            assertThat(result).isInstanceOf(ErrorValue.class);
        }

        @Test
        @DisplayName("getFirst() on empty returns ErrorValue")
        void whenGetFirstOnEmptyThenReturnsErrorValue() {
            val result = Value.EMPTY_ARRAY.getFirst();

            assertThat(result).isInstanceOf(ErrorValue.class);
        }

        @Test
        @DisplayName("getLast() on empty returns ErrorValue")
        void whenGetLastOnEmptyThenReturnsErrorValue() {
            val result = Value.EMPTY_ARRAY.getLast();

            assertThat(result).isInstanceOf(ErrorValue.class);
        }
    }

    @Nested
    @DisplayName("Immutability")
    class ImmutabilityTests {

        @Test
        @DisplayName("iterator().remove() throws UnsupportedOperationException")
        void whenIteratorRemoveThenThrowsUnsupportedOperationException() {
            val array = ArrayValue.builder().add(Value.of(1)).add(Value.of(2)).build();
            val iter  = array.iterator();
            iter.next();

            assertThatThrownBy(iter::remove).isInstanceOf(UnsupportedOperationException.class);
        }

        @Test
        @DisplayName("listIterator().set() throws UnsupportedOperationException")
        void whenListIteratorSetThenThrowsUnsupportedOperationException() {
            val array = ArrayValue.builder().add(Value.of(1)).add(Value.of(2)).build();
            val iter  = array.listIterator();
            iter.next();

            val newValue = Value.of(99);
            assertThatThrownBy(() -> iter.set(newValue)).isInstanceOf(UnsupportedOperationException.class);
        }

        @Test
        @DisplayName("listIterator().add() throws UnsupportedOperationException")
        void whenListIteratorAddThenThrowsUnsupportedOperationException() {
            val array    = ArrayValue.builder().add(Value.of(1)).add(Value.of(2)).build();
            val iter     = array.listIterator();
            val newValue = Value.of(99);

            assertThatThrownBy(() -> iter.add(newValue)).isInstanceOf(UnsupportedOperationException.class);
        }

        @Test
        @DisplayName("Mutating the caller's source list after construction does not change the ArrayValue")
        void whenCallerMutatesSourceListAfterConstructionThenArrayValueIsUnaffected() {
            val source = new ArrayList<Value>();
            source.add(Value.of(1));
            source.add(Value.of(2));
            val array = new ArrayValue(source);

            source.add(Value.of(3));
            source.set(0, Value.of(99));
            source.clear();

            assertThat(array).hasSize(2).containsExactly(Value.of(1), Value.of(2));
        }
    }

    @Nested
    @DisplayName("List Semantics")
    class ListSemanticsTests {

        @Test
        @DisplayName("List interface methods work correctly")
        void whenListInterfaceMethodsCalledThenWorkCorrectly() {
            val array = ArrayValue.builder().add(Value.of(1)).add(Value.of(2)).add(Value.of(3)).build();

            assertThat(array).isNotEmpty().hasSize(3).contains(Value.of(2));
            assertThat(array.indexOf(Value.of(2))).isEqualTo(array.lastIndexOf(Value.of(2))).isEqualTo(1);
        }

        @Test
        @DisplayName("subList returns ArrayValue")
        void whenSubListCalledThenReturnsArrayValue() {
            val array = ArrayValue.builder().add(Value.of(1)).add(Value.of(2)).add(Value.of(3)).build();

            val subList = array.subList(1, 3);

            assertThat(subList).isInstanceOf(ArrayValue.class).containsExactly(Value.of(2), Value.of(3));
        }

        @Test
        @DisplayName("Iterators work correctly")
        void whenIteratorsUsedThenWorkCorrectly() {
            val array = ArrayValue.builder().add(Value.of(1)).add(Value.of(2)).build();

            val iterator = array.iterator();
            assertThat(iterator).satisfies(actual -> {
                assertThat(actual.hasNext()).isTrue();
                assertThat(actual.next()).isEqualTo(Value.of(1));
            });

            val listIterator = array.listIterator();
            assertThat(listIterator).satisfies(actual -> {
                assertThat(actual.hasNext()).isTrue();
                assertThat(actual.next()).isEqualTo(Value.of(1));
            });

            val listIteratorAtIndex = array.listIterator(1);
            assertThat(listIteratorAtIndex).satisfies(actual -> {
                assertThat(actual.hasNext()).isTrue();
                assertThat(actual.next()).isEqualTo(Value.of(2));
            });
        }
    }

    @Nested
    @DisplayName("Equality and ToString")
    class EqualityAndToStringTests {

        @Test
        @DisplayName("equals() compares by List equality")
        void whenEqualsCalledThenComparesByListEquality() {
            val array1    = ArrayValue.builder().add(Value.of(1)).add(Value.of(2)).build();
            val array2    = ArrayValue.builder().add(Value.of(1)).add(Value.of(2)).build();
            val array3    = ArrayValue.builder().add(Value.of(1)).add(Value.of(3)).build();
            val plainList = List.of(Value.of(1), Value.of(2));

            assertThat(array1).isEqualTo(array2).isEqualTo(plainList).isNotEqualTo(array3).hasSameHashCodeAs(array2);
        }

        @Test
        @DisplayName("toString() for empty array shows []")
        void whenToStringOnEmptyThenShowsBrackets() {
            assertThat(Value.EMPTY_ARRAY).hasToString("[]");
        }

        @Test
        @DisplayName("toString() shows elements")
        void whenToStringThenShowsElements() {
            val array = ArrayValue.builder().add(Value.of(1)).add(Value.of(2)).build();

            assertThat(array.toString()).contains("1").contains("2");
        }

        @Test
        @DisplayName("toString() handles nested arrays")
        void whenToStringWithNestedArraysThenShowsNested() {
            val inner = ArrayValue.builder().add(Value.of(1)).add(Value.of(2)).build();
            val outer = ArrayValue.builder().add(inner).add(Value.of(3)).build();

            val result = outer.toString();

            assertThat(result).contains("[1, 2]").contains("3");
        }

        @Test
        @DisplayName("toString() handles mixed types")
        void whenToStringWithMixedTypesThenHandlesThem() {
            val array = ArrayValue.builder().add(Value.of(1)).add(Value.of("text")).add(Value.of(true)).add(Value.NULL)
                    .add(Value.UNDEFINED).add(Value.error("test")).build();

            val result = array.toString();

            assertThat(result).contains("1").contains("text").contains("true").contains("null").contains("undefined")
                    .contains("ERROR");
        }
    }

    @Nested
    @DisplayName("Append")
    class AppendTests {

        @Test
        @DisplayName("append() combines two non-empty arrays")
        void whenAppendTwoNonEmptyArraysThenCombinedInOrder() {
            val first  = ArrayValue.builder().add(Value.of(1)).add(Value.of(2)).build();
            val second = ArrayValue.builder().add(Value.of(3)).add(Value.of(4)).build();

            val result = first.append(second);

            assertThat(result).containsExactly(Value.of(1), Value.of(2), Value.of(3), Value.of(4));
        }

        @Test
        @DisplayName("append() to empty array returns the other array unchanged")
        void whenAppendToEmptyArrayThenReturnsOtherArrayIdentity() {
            val other = ArrayValue.builder().add(Value.of(1)).add(Value.of(2)).build();

            val result = Value.EMPTY_ARRAY.append(other);

            assertThat(result).isSameAs(other);
        }

        @Test
        @DisplayName("append() empty array returns this array unchanged")
        void whenAppendEmptyArrayThenReturnsThisArrayIdentity() {
            val first = ArrayValue.builder().add(Value.of(1)).add(Value.of(2)).build();

            val result = first.append(Value.EMPTY_ARRAY);

            assertThat(result).isSameAs(first);
        }

        @Test
        @DisplayName("append() two empty arrays returns empty array")
        void whenAppendTwoEmptyArraysThenReturnsEmptyArray() {
            val result = Value.EMPTY_ARRAY.append(Value.EMPTY_ARRAY);

            assertThat(result).isSameAs(Value.EMPTY_ARRAY);
        }

        @Test
        @DisplayName("append() preserves element order")
        void whenAppendThenPreservesElementOrder() {
            val first  = ArrayValue.builder().add(Value.of("a")).add(Value.of("b")).build();
            val second = ArrayValue.builder().add(Value.of("c")).add(Value.of("d")).build();

            val result = first.append(second);

            assertThat(result).containsExactly(Value.of("a"), Value.of("b"), Value.of("c"), Value.of("d"));
        }

        @Test
        @DisplayName("append() with single element arrays")
        void whenAppendSingleElementArraysThenCombinesCorrectly() {
            val first  = ArrayValue.builder().add(Value.of(1)).build();
            val second = ArrayValue.builder().add(Value.of(2)).build();

            val result = first.append(second);

            assertThat(result).containsExactly(Value.of(1), Value.of(2));
        }
    }

    static Stream<Arguments> provideBuilderCases() {
        val expected = List.of(Value.of(1), Value.of(2), Value.of(3));
        return Stream.of(arguments("add()", expected), arguments("addAll(varargs)", expected),
                arguments("addAll(collection)", expected));
    }
}
