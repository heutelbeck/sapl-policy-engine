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
package io.sapl.lsp.sapl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

import org.eclipse.lsp4j.Position;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import io.sapl.api.attributes.Attribute;
import io.sapl.api.attributes.AttributeAccessContext;
import io.sapl.api.attributes.EnvironmentAttribute;
import io.sapl.api.documentation.DocumentationBundle;
import io.sapl.api.documentation.EntryDocumentation;
import io.sapl.api.documentation.EntryType;
import io.sapl.api.documentation.LibraryDocumentation;
import io.sapl.api.documentation.LibraryType;
import io.sapl.api.documentation.ParameterDocumentation;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.TextValue;
import io.sapl.attributes.libraries.HttpPolicyInformationPoint;
import io.sapl.lsp.configuration.ConfigurationManager;
import io.sapl.lsp.configuration.LSPConfiguration;

@DisplayName("SAPL hover provider")
class SAPLHoverProviderTests {

    private static final String HTTP_GET              = "http.get";
    private static final String OVERLOADED_FUNCTION   = "sample.pick";
    private static final String ONE_PARAMETER         = "Picks with one parameter.";
    private static final String TWO_PARAMETERS        = "Picks with two parameters.";
    private static final int    CONDITION_LINE        = 2;
    private static final int    CONDITION_INDENT      = 4;
    private static final String CONDITION             = "CONDITION";
    private static final String POLICY_WITH_CONDITION = """
            policy "test"
            permit
                CONDITION;
            """;

    private static final Comparator<EntryDocumentation> ENVIRONMENT_ATTRIBUTES_AND_FEW_PARAMETERS_FIRST = Comparator
            .<EntryDocumentation, Boolean>comparing(entry -> entry.type() != EntryType.ENVIRONMENT_ATTRIBUTE)
            .thenComparing(entry -> entry.parameters().size());

    private record EntryOrder(String name, Comparator<EntryDocumentation> comparator) {}

    private final SAPLHoverProvider    provider             = new SAPLHoverProvider();
    private final ConfigurationManager configurationManager = new ConfigurationManager();

    @Nested
    @DisplayName("function hover")
    class FunctionHover {

        @Test
        @DisplayName("returns hover for known standard function")
        void whenHoveringOverStandardFunction_thenReturnsHover() {
            var document = new SAPLParsedDocument("test.sapl", """
                    policy "test"
                    permit
                        standard.length("hello") > 3;
                    """);

            var hover = provider.provideHover(document, new Position(2, 14), configurationManager);

            assertThat(hover).isNotNull();
            assertThat(hover.getContents().getRight().getValue()).contains("length");
        }

        @ParameterizedTest(name = "{0}, {3}")
        @MethodSource("overloadedFunctionHovers")
        @DisplayName("shows the functions of the name under the cursor that take the given arguments, whatever the order of the entries of their library")
        void whenFunctionsShareOneNameThenHoverShowsTheOnesTakingTheArguments(String call, String expression,
                String documentation, String order, Comparator<EntryDocumentation> entryOrder) {
            var document = policyWithCondition(expression);
            var column   = CONDITION_INDENT + expression.indexOf(OVERLOADED_FUNCTION) + 1;

            var hover = provider.provideHover(document, new Position(CONDITION_LINE, column),
                    withEntriesOrdered(entryOrder));

            assertThat(hover).isNotNull().extracting(shown -> shown.getContents().getRight().getValue()).asString()
                    .isEqualTo("**" + OVERLOADED_FUNCTION + "**\n\n" + documentation);
        }

        static Stream<Arguments> overloadedFunctionHovers() {
            var cases = new ArrayList<Arguments>();
            for (var order : entryOrders()) {
                cases.add(arguments("call with one argument", "sample.pick(1) == 1", ONE_PARAMETER, order.name(),
                        order.comparator()));
                cases.add(arguments("call with two arguments", "sample.pick(1, 2) == 1", TWO_PARAMETERS, order.name(),
                        order.comparator()));
                cases.add(arguments("filter with one argument", "subject |- sample.pick(1) == 1", TWO_PARAMETERS,
                        order.name(), order.comparator()));
                cases.add(arguments("call no function takes", "sample.pick() == 1",
                        ONE_PARAMETER + "\n\n" + TWO_PARAMETERS, order.name(), order.comparator()));
            }
            return cases.stream();
        }

        @Test
        @DisplayName("returns null for cursor on keyword")
        void whenHoveringOverKeyword_thenReturnsNull() {
            var document = new SAPLParsedDocument("test.sapl", """
                    policy "test"
                    permit
                    """);

            var hover = provider.provideHover(document, new Position(1, 2), configurationManager);

            assertThat(hover).isNull();
        }

    }

    @Nested
    @DisplayName("attribute hover")
    class AttributeHover {

        @Test
        @DisplayName("returns hover for known environment attribute")
        void whenHoveringOverEnvironmentAttribute_thenReturnsHover() {
            var document = new SAPLParsedDocument("test.sapl", """
                    policy "test"
                    permit
                        <time.now> != undefined;
                    """);

            var hover = provider.provideHover(document, new Position(2, 10), configurationManager);

            assertThat(hover).isNotNull();
            assertThat(hover.getContents().getRight().getValue()).contains("now");
        }

        @MethodSource("httpGetHovers")
        @ParameterizedTest(name = "{0}, {3}")
        @DisplayName("shows the documentation of the attribute under the cursor, whatever the order of the entries of its library")
        void whenAttributesShareOneNameThenHoverShowsTheOneUnderTheCursor(String attribute, String expression,
                String documentation, String order, Comparator<EntryDocumentation> entryOrder) {
            var document = policyWithCondition(expression);
            var column   = CONDITION_INDENT + expression.indexOf(HTTP_GET) + 1;

            var hover = provider.provideHover(document, new Position(CONDITION_LINE, column),
                    withEntriesOrdered(entryOrder));

            assertThat(hover).isNotNull().extracting(shown -> shown.getContents().getRight().getValue()).asString()
                    .contains(documentation).doesNotContain(otherHttpGetDocumentation(documentation));
        }

        static Stream<Arguments> httpGetHovers() throws NoSuchMethodException {
            var cases = new ArrayList<Arguments>();
            for (var order : entryOrders()) {
                cases.add(arguments("environment attribute", "<http.get({})>.status == 200", environmentGet(),
                        order.name(), order.comparator()));
                cases.add(arguments("attribute without arguments", "\"https://example.com\".<http.get>.status == 200",
                        entityGet(), order.name(), order.comparator()));
                cases.add(
                        arguments("attribute with one argument", "\"https://example.com\".<http.get({})>.status == 200",
                                entityGetWithSettings(), order.name(), order.comparator()));
            }
            return cases.stream();
        }

    }

    /** The orders the entries of a library are put in, each with its name. */
    private static List<EntryOrder> entryOrders() {
        return List.of(
                new EntryOrder("environment attributes and few parameters first",
                        ENVIRONMENT_ATTRIBUTES_AND_FEW_PARAMETERS_FIRST),
                new EntryOrder("environment attributes and few parameters last",
                        ENVIRONMENT_ATTRIBUTES_AND_FEW_PARAMETERS_FIRST.reversed()));
    }

    private static SAPLParsedDocument policyWithCondition(String expression) {
        return new SAPLParsedDocument("test.sapl", POLICY_WITH_CONDITION.replace(CONDITION, expression));
    }

    private static String environmentGet() throws NoSuchMethodException {
        return HttpPolicyInformationPoint.class.getMethod("get", AttributeAccessContext.class, ObjectValue.class)
                .getAnnotation(EnvironmentAttribute.class).docs().strip();
    }

    private static String entityGet() throws NoSuchMethodException {
        return HttpPolicyInformationPoint.class.getMethod("get", TextValue.class, AttributeAccessContext.class)
                .getAnnotation(Attribute.class).docs().strip();
    }

    private static String entityGetWithSettings() throws NoSuchMethodException {
        return HttpPolicyInformationPoint.class
                .getMethod("get", TextValue.class, AttributeAccessContext.class, ObjectValue.class)
                .getAnnotation(Attribute.class).docs().strip();
    }

    private static String[] otherHttpGetDocumentation(String shown) {
        try {
            return Stream.of(environmentGet(), entityGet(), entityGetWithSettings())
                    .filter(documentation -> !documentation.equals(shown)).toArray(String[]::new);
        } catch (NoSuchMethodException e) {
            throw new AssertionError(e);
        }
    }

    /** A function library that holds two functions of one name. */
    private static LibraryDocumentation overloadedFunctionLibrary() {
        var first  = ParameterDocumentation.untyped("first");
        var second = ParameterDocumentation.untyped("second");
        return new LibraryDocumentation(LibraryType.FUNCTION_LIBRARY, "sample", "", "", List.of(
                new EntryDocumentation(EntryType.FUNCTION, "pick", ONE_PARAMETER, null, List.of(first)),
                new EntryDocumentation(EntryType.FUNCTION, "pick", TWO_PARAMETERS, null, List.of(first, second))));
    }

    /**
     * The standard configuration and a library with two functions of one name,
     * with the entries of every library in an order.
     */
    private static ConfigurationManager withEntriesOrdered(Comparator<EntryDocumentation> entryOrder) {
        var standard  = new ConfigurationManager().getConfigurationForUri("test.sapl");
        var libraries = Stream
                .concat(standard.documentationBundle().libraries().stream(), Stream.of(overloadedFunctionLibrary()))
                .map(library -> new LibraryDocumentation(library.type(), library.name(), library.description(),
                        library.documentation(), library.entries().stream().sorted(entryOrder).toList()))
                .toList();
        var ordered   = new LSPConfiguration(standard.configurationId(), new DocumentationBundle(libraries),
                standard.variables(), standard.functionBroker());
        return new ConfigurationManager(configurationId -> ordered);
    }

}
