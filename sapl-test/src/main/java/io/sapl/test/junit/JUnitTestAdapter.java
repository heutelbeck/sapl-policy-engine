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
package io.sapl.test.junit;

import static io.sapl.api.pdp.configuration.CombiningAlgorithm.DefaultDecision.ABSTAIN;
import static io.sapl.api.pdp.configuration.CombiningAlgorithm.ErrorHandling.PROPAGATE;
import static io.sapl.api.pdp.configuration.CombiningAlgorithm.VotingMode.PRIORITY_DENY;

import io.sapl.api.pdp.configuration.CombiningAlgorithm;
import io.sapl.test.grammar.antlr.SAPLTestParser.RequirementContext;
import io.sapl.test.grammar.antlr.SAPLTestParser.SaplTestContext;
import io.sapl.test.grammar.antlr.SAPLTestParser.ScenarioContext;
import io.sapl.test.lang.SaplTestParser;
import io.sapl.test.plain.*;
import lombok.val;
import org.junit.jupiter.api.*;
import org.opentest4j.AssertionFailedError;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.Stream;

import static io.sapl.compiler.util.StringsUtil.unquoteString;

/**
 * JUnit 5 test adapter for executing SAPL test definitions.
 * <p>
 * Extend this class and place it in your test sources. All {@code .sapltest}
 * files in {@code src/test/resources} will be discovered and executed as JUnit
 * dynamic tests.
 * <p>
 * Example:
 *
 * <pre>{@code
 * public class SaplTests extends JUnitTestAdapter {
 *     // Empty body is sufficient for basic usage
 * }
 * }</pre>
 * <p>
 * Override {@link #getFixtureRegistrations()} to register function libraries
 * and PIPs for use in tests.
 */
public class JUnitTestAdapter {

    static final String ERROR_FAILED_TO_READ_TEST_FILE = "Failed to read test file: %s";
    static final String ERROR_TEST_EXECUTION           = "Test execution error: %s";

    private List<SaplDocument> policies;
    private TestConfiguration  config;

    /**
     * JUnit 5 test factory that discovers and creates dynamic tests from
     * {@code .sapltest} files.
     *
     * @return list of dynamic test containers, one per {@code .sapltest} file
     */
    @TestFactory
    @DisplayName("SAPLTest")
    public List<DynamicContainer> getTests() {
        // Discover policies once for all tests
        policies = discoverPolicies();

        // Create base configuration (will be augmented per test file)
        config = createConfiguration();

        return TestDiscoveryHelper.discoverTests().stream().map(this::createTestContainer).toList();
    }

    /**
     * Override to register function libraries and PIPs for test execution.
     * <p>
     * Example:
     *
     * <pre>{@code
     * @Override
     * protected Map<ImportType, Map<String, Object>> getFixtureRegistrations() {
     *     return Map.of(ImportType.STATIC_FUNCTION_LIBRARY, Map.of("temporal", new TemporalFunctionLibrary()),
     *             ImportType.PIP, Map.of("myPip", new MyPolicyInformationPoint()));
     * }
     * }</pre>
     *
     * @return map of import type to name-to-object registrations
     */
    protected Map<ImportType, Map<String, Object>> getFixtureRegistrations() {
        return Map.of();
    }

    /**
     * Override to specify a custom combining algorithm for integration tests.
     * Default is priority deny or abstain errors propagate.
     *
     * @return the combining algorithm to use
     */
    protected CombiningAlgorithm getDefaultCombiningAlgorithm() {
        return new CombiningAlgorithm(PRIORITY_DENY, ABSTAIN, PROPAGATE);
    }

    /**
     * Override to specify custom policy directories to search.
     * Default searches "policies" and "policiesIT" under src/main/resources.
     *
     * @return list of directory names under src/main/resources to search for
     * policies
     */
    protected List<String> getPolicyDirectories() {
        return List.of("policies", "policiesIT");
    }

    /**
     * Discovers all SAPL policies from configured directories.
     */
    private List<SaplDocument> discoverPolicies() {
        val allPolicies = new ArrayList<SaplDocument>();

        for (val directory : getPolicyDirectories()) {
            val found = PolicyDiscoveryHelper.discoverPolicies(directory);
            allPolicies.addAll(found);
        }

        // Also check root for any policies
        if (allPolicies.isEmpty()) {
            allPolicies.addAll(PolicyDiscoveryHelper.discoverPolicies());
        }

        return allPolicies;
    }

    /**
     * Creates the test configuration with discovered policies.
     */
    TestConfiguration createConfiguration() {
        val documents = policies == null ? List.<SaplDocument>of() : policies;
        val builder   = TestConfiguration.builder().withSaplDocuments(documents)
                .withDefaultAlgorithm(getDefaultCombiningAlgorithm());

        // Register function libraries.
        val registrations = getFixtureRegistrations();
        registerAll(registrations.get(ImportType.FUNCTION_LIBRARY), builder::withFunctionLibrary);
        registerAll(registrations.get(ImportType.STATIC_FUNCTION_LIBRARY), builder::withFunctionLibrary);

        // Register PIPs.
        registerAll(registrations.get(ImportType.PIP), builder::withPolicyInformationPoint);
        registerAll(registrations.get(ImportType.STATIC_PIP), builder::withPolicyInformationPoint);

        return builder.build();
    }

    private static void registerAll(Map<String, Object> imports, Consumer<Object> register) {
        if (imports != null) {
            for (val entry : imports.entrySet()) {
                register.accept(entry.getValue());
            }
        }
    }

    private DynamicContainer createTestContainer(String relativePath) {
        val filePath = Path.of(TestDiscoveryHelper.RESOURCES_ROOT, relativePath);
        val uri      = filePath.toUri();

        try {
            val content      = Files.readString(filePath);
            val saplTest     = SaplTestParser.parse(content);
            val testDocument = new SaplTestDocument(relativePath, relativePath, content);
            val tests        = buildDynamicTests(saplTest, testDocument);
            return DynamicContainer.dynamicContainer(relativePath, uri, tests);
        } catch (IOException exception) {
            return DynamicContainer.dynamicContainer(relativePath, uri,
                    Stream.of(DynamicTest.dynamicTest("Parse Error", () -> {
                        throw new UncheckedIOException(ERROR_FAILED_TO_READ_TEST_FILE.formatted(relativePath),
                                exception);
                    })));
        } catch (Exception exception) {
            return DynamicContainer.dynamicContainer(relativePath, uri,
                    Stream.of(DynamicTest.dynamicTest("Parse Error", () -> {
                        throw exception;
                    })));
        }
    }

    private Stream<DynamicNode> buildDynamicTests(SaplTestContext saplTest, SaplTestDocument testDocument) {
        return saplTest.requirement().stream().map(req -> buildRequirementContainer(req, testDocument));
    }

    private DynamicContainer buildRequirementContainer(RequirementContext requirement, SaplTestDocument testDocument) {
        val name      = unquoteString(requirement.name.getText());
        val scenarios = requirement.scenario().stream().map(s -> buildScenarioTest(requirement, s, testDocument));
        return DynamicContainer.dynamicContainer(name, scenarios);
    }

    private DynamicTest buildScenarioTest(RequirementContext requirement, ScenarioContext scenario,
            SaplTestDocument testDocument) {
        val name = unquoteString(scenario.name.getText());
        return DynamicTest.dynamicTest(name, () -> executeScenario(requirement, scenario, testDocument));
    }

    /**
     * Executes a single scenario and throws on failure.
     */
    private void executeScenario(RequirementContext requirement, ScenarioContext scenario,
            SaplTestDocument testDocument) {
        val interpreter = new ScenarioInterpreter(config);
        val result      = interpreter.execute(testDocument, requirement, scenario);

        if (result.status() == TestStatus.FAILED) {
            throw new AssertionFailedError(result.failureMessage());
        } else if (result.status() == TestStatus.ERROR) {
            val cause = result.failureCause();
            if (cause != null) {
                throw new AssertionFailedError(ERROR_TEST_EXECUTION.formatted(cause.getMessage()), cause);
            } else {
                throw new AssertionFailedError(ERROR_TEST_EXECUTION.formatted(result.failureMessage()));
            }
        }
        // PASSED means the test succeeds.
    }
}
