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
package io.sapl.documentation;

import io.sapl.api.attributes.Attribute;
import io.sapl.api.attributes.AttributeAccessContext;
import io.sapl.api.attributes.EnvironmentAttribute;
import io.sapl.api.attributes.PolicyInformationPoint;
import io.sapl.api.documentation.EntryDocumentation;
import io.sapl.api.documentation.EntryType;
import io.sapl.api.documentation.LibraryDocumentation;
import io.sapl.api.documentation.ParameterDocumentation;
import io.sapl.api.documentation.LibraryType;
import io.sapl.api.functions.Function;
import io.sapl.api.functions.FunctionLibrary;
import io.sapl.api.model.*;
import io.sapl.functions.libraries.FilterFunctionLibrary;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.InstanceOfAssertFactories.list;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@DisplayName("LibraryDocumentationExtractor")
class LibraryDocumentationExtractorTests {

    @Test
    void whenExtractingFunctionLibraryThenLibraryMetadataIsExtracted() {
        val documentation = LibraryDocumentationExtractor.extractFunctionLibrary(FilterFunctionLibrary.class);

        assertThat(documentation)
                .extracting(LibraryDocumentation::type, LibraryDocumentation::name, LibraryDocumentation::description)
                .containsExactly(LibraryType.FUNCTION_LIBRARY, "filter", FilterFunctionLibrary.DESCRIPTION);
    }

    @Test
    void whenExtractingFunctionLibraryThenFunctionEntriesAreExtracted() {
        val documentation = LibraryDocumentationExtractor.extractFunctionLibrary(FilterFunctionLibrary.class);

        assertThat(documentation.entries()).isNotEmpty();

        val blackenEntry = documentation.findEntry("blacken");
        assertThat(blackenEntry).isNotNull().satisfies(entry -> assertThat(entry.type()).isEqualTo(EntryType.FUNCTION))
                .satisfies(entry -> assertThat(entry.documentation()).startsWith("Blacken text"));
    }

    @Test
    void whenExtractingClassWithoutAnnotationThenExceptionIsThrown() {
        assertThatThrownBy(() -> LibraryDocumentationExtractor.extractFunctionLibrary(String.class))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(LibraryDocumentationExtractor.ERROR_NOT_ANNOTATED_WITH_FUNCTION_LIBRARY
                        .formatted(String.class.getName()));
    }

    @Test
    void whenExtractingPipWithoutAnnotationThenExceptionIsThrown() {
        assertThatThrownBy(() -> LibraryDocumentationExtractor.extractPolicyInformationPoint(String.class))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(LibraryDocumentationExtractor.ERROR_NOT_ANNOTATED_WITH_POLICY_INFORMATION_POINT
                        .formatted(String.class.getName()));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("parameterTypeDerivationCases")
    void whenExtractingFunctionParameterThenTypeIsDerivedFromValueClass(String functionName, String expectedType) {
        val documentation = LibraryDocumentationExtractor.extractFunctionLibrary(TestFunctionLibrary.class);
        val entry         = documentation.findEntry(functionName);

        assertThat(entry).isNotNull().extracting(EntryDocumentation::parameters)
                .asInstanceOf(list(ParameterDocumentation.class)).singleElement()
                .extracting(ParameterDocumentation::allowedTypes).isEqualTo(List.of(expectedType));
    }

    static Stream<Arguments> parameterTypeDerivationCases() {
        return Stream.of(arguments("textFunction", "Text"), arguments("numberFunction", "Number"),
                arguments("boolFunction", "Bool"), arguments("arrayFunction", "Array"),
                arguments("objectFunction", "Object"), arguments("genericFunction", "Value"));
    }

    @Test
    void whenExtractingFunctionWithNamedParameterThenParameterNameIsExtracted() {
        val documentation = LibraryDocumentationExtractor.extractFunctionLibrary(TestFunctionLibrary.class);
        val entry         = documentation.findEntry("textFunction");

        assertThat(entry.parameters().getFirst().name()).isEqualTo("incantation");
    }

    @Test
    void whenExtractingFunctionWithMixedParametersThenEachTypeIsDerived() {
        val documentation = LibraryDocumentationExtractor.extractFunctionLibrary(TestFunctionLibrary.class);
        val entry         = documentation.findEntry("mixedFunction");

        assertThat(entry).isNotNull().extracting(EntryDocumentation::parameters)
                .asInstanceOf(list(ParameterDocumentation.class)).extracting(ParameterDocumentation::allowedTypes)
                .containsExactly(List.of("Text"), List.of("Number"), List.of("Bool"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("varArgsCases")
    void whenExtractingFunctionWithVarArgsThenVarArgsIsDetectedAndTypeIsDerived(String functionName,
            String expectedType) {
        val documentation = LibraryDocumentationExtractor.extractFunctionLibrary(TestFunctionLibrary.class);
        val entry         = documentation.findEntry(functionName);

        assertThat(entry).isNotNull().extracting(EntryDocumentation::parameters)
                .asInstanceOf(list(ParameterDocumentation.class)).singleElement()
                .extracting(ParameterDocumentation::varArgs, ParameterDocumentation::allowedTypes)
                .containsExactly(true, List.of(expectedType));
    }

    static Stream<Arguments> varArgsCases() {
        return Stream.of(arguments("typedVarArgs", "Text"), arguments("genericVarArgs", "Value"));
    }

    @Test
    void whenExtractingPolicyInformationPointThenPipMetadataIsExtracted() {
        val documentation = LibraryDocumentationExtractor.extractPolicyInformationPoint(TestPip.class);

        assertThat(documentation)
                .extracting(LibraryDocumentation::type, LibraryDocumentation::name, LibraryDocumentation::description)
                .containsExactly(LibraryType.POLICY_INFORMATION_POINT, "cultist",
                        "Provides cultist-related attributes");
    }

    @Test
    void whenExtractingEnvironmentAttributeThenEntryTypeIsCorrect() {
        val documentation = LibraryDocumentationExtractor.extractPolicyInformationPoint(TestPip.class);
        val entry         = documentation.findEntry("moonPhase");

        assertThat(entry).isNotNull().extracting(EntryDocumentation::type, EntryDocumentation::documentation)
                .containsExactly(EntryType.ENVIRONMENT_ATTRIBUTE, "Current phase of the moon");
    }

    @Test
    void whenExtractingEntityAttributeThenEntryTypeIsCorrect() {
        val documentation = LibraryDocumentationExtractor.extractPolicyInformationPoint(TestPip.class);
        val entry         = documentation.findEntry("madnessLevel");

        assertThat(entry).isNotNull().extracting(EntryDocumentation::type, EntryDocumentation::documentation)
                .containsExactly(EntryType.ATTRIBUTE, "Retrieves the madness level of an entity");
    }

    @Test
    void whenExtractingAttributeWithParametersThenParametersExcludeEntityAndVariables() {
        val documentation = LibraryDocumentationExtractor.extractPolicyInformationPoint(TestPip.class);
        val entry         = documentation.findEntry("forbiddenName");

        assertThat(entry).isNotNull().extracting(EntryDocumentation::parameters)
                .asInstanceOf(list(ParameterDocumentation.class)).singleElement()
                .extracting(ParameterDocumentation::name, ParameterDocumentation::allowedTypes)
                .containsExactly("realm", List.of("Text"));
    }

    @Test
    void whenExtractingEnvironmentAttributeWithParametersThenParametersExcludeVariables() {
        val documentation = LibraryDocumentationExtractor.extractPolicyInformationPoint(TestPip.class);
        val entry         = documentation.findEntry("eldritchHour");

        assertThat(entry).isNotNull().extracting(EntryDocumentation::parameters)
                .asInstanceOf(list(ParameterDocumentation.class)).singleElement()
                .extracting(ParameterDocumentation::name, ParameterDocumentation::allowedTypes)
                .containsExactly("timezone", List.of("Number"));
    }

    @Test
    @DisplayName("the documentation of a PIP lists the attributes it inherits, as the PIP serves them")
    void whenThePipInheritsAttributesThenTheyAreDocumented() {
        val documentation = LibraryDocumentationExtractor.extractPolicyInformationPoint(InheritingTestPip.class);

        assertThat(documentation.entries()).extracting(EntryDocumentation::name).containsExactlyInAnyOrder("moonPhase",
                "eldritchHour", "madnessLevel", "forbiddenName", "omen");
    }

    @Test
    @DisplayName("the documentation of a PIP lists an attribute that narrows the return type of an interface method once")
    void whenAnAttributeNarrowsTheReturnTypeOfAnInterfaceMethodThenItIsDocumentedOnce() {
        val documentation = LibraryDocumentationExtractor.extractPolicyInformationPoint(NarrowingTestPip.class);

        assertThat(documentation.entries()).extracting(EntryDocumentation::name).containsExactly("status");
    }

    @Test
    void whenGeneratingFunctionCodeTemplateThenTemplateIsCorrect() {
        val documentation = LibraryDocumentationExtractor.extractFunctionLibrary(TestFunctionLibrary.class);
        val entry         = documentation.findEntry("mixedFunction");

        assertThat(entry.codeTemplate("test")).isEqualTo("test.mixedFunction(name, power, isActive)");
    }

    @Test
    void whenGeneratingAttributeCodeTemplateThenTemplateHasAngleBrackets() {
        val documentation = LibraryDocumentationExtractor.extractPolicyInformationPoint(TestPip.class);
        val entry         = documentation.findEntry("moonPhase");

        assertThat(entry.codeTemplate("cultist")).isEqualTo("<cultist.moonPhase>");
    }

    @Test
    void whenExtractingLibraryWithDefaultNameThenClassNameIsUsed() {
        val documentation = LibraryDocumentationExtractor.extractFunctionLibrary(DefaultNameLibrary.class);

        assertThat(documentation.name()).isEqualTo("DefaultNameLibrary");
    }

    @Test
    void whenExtractingFunctionWithDefaultNameThenMethodNameIsUsed() {
        val documentation = LibraryDocumentationExtractor.extractFunctionLibrary(DefaultNameLibrary.class);

        assertThat(documentation.findEntry("defaultNameFunction")).isNotNull();
    }

    @Test
    void whenExtractingFunctionWithCustomNameThenCustomNameIsUsed() {
        val documentation = LibraryDocumentationExtractor.extractFunctionLibrary(TestFunctionLibrary.class);

        assertThat(documentation.findEntry("chant")).isNotNull();
    }

    @Test
    void whenExtractingFunctionWithSchemaThenSchemaIsIncluded() {
        val documentation = LibraryDocumentationExtractor.extractFunctionLibrary(TestFunctionLibrary.class);
        val entry         = documentation.findEntry("schemaFunction");

        assertThat(entry).isNotNull().extracting(EntryDocumentation::schema).isEqualTo("""
                {"type":"string"}""");
    }

    // Test fixtures

    @FunctionLibrary(name = "test", description = "Test function library")
    static class TestFunctionLibrary {

        @Function(docs = "Text parameter function")
        public static TextValue textFunction(TextValue incantation) {
            throw new UnsupportedOperationException();
        }

        @Function(docs = "Number parameter function")
        public static NumberValue numberFunction(NumberValue count) {
            throw new UnsupportedOperationException();
        }

        @Function(docs = "Boolean parameter function")
        public static BooleanValue boolFunction(BooleanValue isOpen) {
            throw new UnsupportedOperationException();
        }

        @Function(docs = "Array parameter function")
        public static ArrayValue arrayFunction(ArrayValue signs) {
            throw new UnsupportedOperationException();
        }

        @Function(docs = "Object parameter function")
        public static ObjectValue objectFunction(ObjectValue metadata) {
            throw new UnsupportedOperationException();
        }

        @Function(docs = "Generic parameter function")
        public static Value genericFunction(Value offering) {
            throw new UnsupportedOperationException();
        }

        @Function(docs = "Mixed parameter function")
        public static Value mixedFunction(TextValue name, NumberValue power, BooleanValue isActive) {
            throw new UnsupportedOperationException();
        }

        @Function(name = "chant", docs = "Custom named function")
        public static TextValue ritualChant(TextValue... components) {
            throw new UnsupportedOperationException();
        }

        @Function(docs = "Typed varargs function")
        public static TextValue typedVarArgs(TextValue... incantations) {
            throw new UnsupportedOperationException();
        }

        @Function(docs = "Generic varargs function")
        public static Value genericVarArgs(Value... offerings) {
            throw new UnsupportedOperationException();
        }

        @Function(docs = "Function with schema", schema = """
                {"type":"string"}""")
        public static Value schemaFunction() {
            throw new UnsupportedOperationException();
        }
    }

    @PolicyInformationPoint(name = "cultist", description = "Provides cultist-related attributes")
    static class TestPip {

        @EnvironmentAttribute(docs = "Current phase of the moon")
        public io.sapl.api.stream.Stream<TextValue> moonPhase(AttributeAccessContext ctx) {
            throw new UnsupportedOperationException();
        }

        @EnvironmentAttribute(docs = "Eldritch hour in given timezone")
        public io.sapl.api.stream.Stream<NumberValue> eldritchHour(AttributeAccessContext ctx, NumberValue timezone) {
            throw new UnsupportedOperationException();
        }

        @Attribute(docs = "Retrieves the madness level of an entity")
        public io.sapl.api.stream.Stream<NumberValue> madnessLevel(Value entity, AttributeAccessContext ctx) {
            throw new UnsupportedOperationException();
        }

        @Attribute(docs = "Gets the entity's forbidden name in a realm")
        public io.sapl.api.stream.Stream<TextValue> forbiddenName(Value entity, AttributeAccessContext ctx,
                TextValue realm) {
            throw new UnsupportedOperationException();
        }
    }

    @PolicyInformationPoint(name = "heir")
    static class InheritingTestPip extends TestPip {

        @EnvironmentAttribute(docs = "An omen")
        public io.sapl.api.stream.Stream<TextValue> omen() {
            throw new UnsupportedOperationException();
        }
    }

    interface StatusSource {
        Value status();
    }

    @PolicyInformationPoint(name = "narrowing")
    static class NarrowingTestPip implements StatusSource {

        @Override
        @EnvironmentAttribute(docs = "The status")
        public TextValue status() {
            throw new UnsupportedOperationException();
        }
    }

    @FunctionLibrary(description = "Library without explicit name")
    static class DefaultNameLibrary {

        @Function
        public static Value defaultNameFunction() {
            throw new UnsupportedOperationException();
        }
    }

}
