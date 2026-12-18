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
package io.sapl.test;

import tools.jackson.databind.json.JsonMapper;
import io.github.classgraph.ClassGraph;
import io.github.classgraph.Resource;
import io.sapl.api.functions.FunctionBroker;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.ReservedIdentifiers;
import io.sapl.api.model.SourceLocation;
import io.sapl.api.model.Value;
import io.sapl.api.model.ValueJsonMarshaller;
import io.sapl.api.pdp.AuthorizationDecision;
import io.sapl.api.pdp.AuthorizationSubscription;
import io.sapl.api.pdp.configuration.PdpData;
import static io.sapl.api.pdp.configuration.CombiningAlgorithm.DefaultDecision.ABSTAIN;
import static io.sapl.api.pdp.configuration.CombiningAlgorithm.ErrorHandling.PROPAGATE;
import static io.sapl.api.pdp.configuration.CombiningAlgorithm.VotingMode.UNIQUE;
import static java.util.stream.Collectors.joining;

import io.sapl.api.pdp.configuration.CombiningAlgorithm;
import io.sapl.api.pdp.configuration.PDPConfiguration;
import io.sapl.attributes.broker.AttributeBroker;
import io.sapl.attributes.broker.pip.PolicyInformationPointAttributeBroker;
import io.sapl.compiler.document.VoteWithCoverage;
import io.sapl.functions.DefaultFunctionBroker;
import io.sapl.functions.libraries.*;
import io.sapl.pdp.PolicyDecisionPointBuilder;
import io.sapl.pdp.PDPComponents;
import io.sapl.pdp.configuration.PDPConfigurationLoader;
import io.sapl.pdp.configuration.bundle.BundleParser;
import io.sapl.pdp.configuration.bundle.BundleSecurityPolicy;
import io.sapl.pdp.interceptors.ReportTextRenderUtil;
import io.sapl.pdp.interceptors.VoteReport;
import io.sapl.test.DecisionExpectation.Check;
import io.sapl.test.MockingFunctionBroker.ArgumentMatcher;
import io.sapl.test.TestFailure.DecisionMismatch;
import io.sapl.test.TestFailure.ExecutionError;
import io.sapl.test.TestFailure.LastVote;
import io.sapl.test.TestFailure.NoDecision;
import io.sapl.test.TestFailure.Part;
import io.sapl.test.TestFailure.PartMismatch;
import io.sapl.test.TestFailure.Reason;
import io.sapl.test.coverage.CoverageAccumulator;
import io.sapl.test.coverage.CoverageWriter;
import io.sapl.test.coverage.TestCoverageRecord;
import io.sapl.test.coverage.TestResult;
import io.sapl.api.stream.Stream;
import io.sapl.compiler.document.TracedVote;
import io.sapl.pdp.MultiplexingBlockingPolicyDecisionPoint;
import io.sapl.pdp.ThreadLocalRandomIdFactory;
import lombok.Getter;
import lombok.NonNull;
import lombok.val;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Test fixture for SAPL policy unit and integration tests.
 * <p>
 * Provides a fluent API following Given-When-Then semantics:
 * <ul>
 * <li><b>Configuration (with...)</b>: Load policies, set algorithm, configure
 * brokers</li>
 * <li><b>Preconditions (given...)</b>: Mock functions, attributes, register
 * variables</li>
 * <li><b>Action (whenDecide)</b>: Submit authorization subscription for
 * evaluation</li>
 * </ul>
 * <p>
 * Two modes are available:
 * <ul>
 * <li><b>Single test</b>: Tests one policy document in isolation with
 * ONLY_ONE_APPLICABLE</li>
 * <li><b>Integration test</b>: Tests multiple policies with configurable
 * combining algorithm</li>
 * </ul>
 *
 * <h2>Single Test Example</h2>
 *
 * <pre>{@code
 * SaplTestFixture.createSingleTest().withPolicy("policy \"admin\" permit subject.role == \"admin\"")
 *         .givenFunction("time.dayOfWeek", args(), Value.of("MONDAY"))
 *         .whenDecide(AuthorizationSubscription.of("alice", "read", "doc"))
 * // ... assertions on the returned Flux
 * }</pre>
 *
 * <h2>Integration Test Example</h2>
 *
 * <pre>{@code
 * SaplTestFixture.createIntegrationTest().withConfigurationFromResources("policies/production")
 *         .givenEnvironmentAttribute("timeMock", "time.now", args(), Value.of("2025-01-06")).whenDecide(subscription)
 * // ... assertions
 * }</pre>
 */
public class SaplTestFixture {

    /**
     * Collection of default function libraries that ship with SAPL.
     * <p>
     * These are the most commonly used libraries for policy evaluation.
     */
    public static final List<Object> DEFAULT_FUNCTION_LIBRARIES = List.of(new StandardFunctionLibrary(),
            new TemporalFunctionLibrary(), new FilterFunctionLibrary(), new ArrayFunctionLibrary(),
            new StringFunctionLibrary(), new GraphFunctionLibrary());

    private static final String COMPILER_OPTION_LOW_LATENCY_MODE = "lowLatencyMode";
    private static final String PDP_ID                           = "default";

    static final String ERROR_BUNDLE_NOT_ALLOWED_IN_SINGLE_TEST          = "withBundle not allowed in single test mode.";
    static final String ERROR_BUNDLE_RESOURCE_NOT_FOUND                  = "Bundle resource not found: %s";
    static final String ERROR_CANNOT_ADD_POLICY_CONFIG_ALREADY_LOADED    = "Cannot add policy when configuration is already loaded from bundle/directory.";
    static final String ERROR_COMBINING_ALG_NOT_ALLOWED_IN_SINGLE_TEST   = "withCombiningAlgorithm not allowed in single test mode.";
    static final String ERROR_CONFIG_FILE_FROM_RES_NOT_ALLOWED           = "withConfigFileFromResource not allowed in single test mode.";
    static final String ERROR_CONFIG_FILE_NOT_ALLOWED_IN_SINGLE_TEST     = "withConfigFile not allowed in single test mode.";
    static final String ERROR_CONFIG_FROM_DIR_NOT_ALLOWED_IN_SINGLE_TEST = "withConfigurationFromDirectory not allowed in single test mode.";
    static final String ERROR_CONFIG_FROM_RES_NOT_ALLOWED_IN_SINGLE_TEST = "withConfigurationFromResources not allowed in single test mode.";
    static final String ERROR_FAILED_READ_BUNDLE_RESOURCE                = "Failed to read bundle resource: %s";
    static final String ERROR_FAILED_READ_PDP_JSON_FROM                  = "Failed to read pdp.json from: %s";
    static final String ERROR_FAILED_READ_PDP_JSON_RESOURCE              = "Failed to read pdp.json resource: %s";
    static final String ERROR_FAILED_READ_POLICY_FILE                    = "Failed to read policy file: %s";
    static final String ERROR_FAILED_READ_POLICY_RESOURCE                = "Failed to read policy resource: %s";
    static final String ERROR_FAILED_READ_RESOURCE                       = "Failed to read resource: %s";
    static final String ERROR_INTEGRATION_TEST_REQUIRES_COMBINING_ALG    = "Integration test mode requires a combining algorithm. Use withCombiningAlgorithm(), withConfigFile(), or load from bundle/directory.";
    static final String ERROR_NO_COMBINING_ALGORITHM_SPECIFIED           = "No combining algorithm specified. Use withCombiningAlgorithm() or load configuration with a combining algorithm.";
    static final String ERROR_RESERVED_VARIABLE_NAME                     = "Variable name '%s' is reserved. Reserved identifiers (%s) refer to authorization subscription fields and cannot be used as variable names.";
    static final String ERROR_RESOURCE_NOT_FOUND                         = "Resource not found: %s";
    static final String ERROR_SINGLE_TEST_ONLY_ONE_POLICY                = "Single test mode only allows one policy document. Use createIntegrationTest() for multiple policies.";
    static final String ERROR_SINGLE_TEST_REQUIRES_EXACTLY_ONE_POLICY    = "Single test mode requires exactly one policy document.";
    static final String ERROR_VERIFIED_BUNDLE_NOT_ALLOWED_IN_SINGLE_TEST = "withVerifiedBundle not allowed in single test mode.";
    static final String ERROR_VERIFIED_BUNDLE_RES_NOT_ALLOWED            = "withVerifiedBundleFromResource not allowed in single test mode.";

    private final boolean singleTestMode;

    private final List<String>        policyDocuments   = new ArrayList<>();
    private final Map<String, String> policyFilePaths   = new HashMap<>();
    private final Map<String, String> filePathsBySource = new HashMap<>();
    private CombiningAlgorithm        combiningAlgorithm;
    private final Map<String, Value>  variables         = new HashMap<>();
    private final Map<String, Value>  secrets           = new HashMap<>();
    private PDPConfiguration          loadedConfiguration;

    private FunctionBroker  customFunctionBroker;
    private AttributeBroker customAttributeBroker;
    private JsonMapper      jsonMapper;
    private Clock           clock;

    private final List<Object> functionLibraries       = new ArrayList<>();
    private final List<Object> policyInformationPoints = new ArrayList<>();

    @Getter
    private final MockingFunctionBroker mockingFunctionBroker = new MockingFunctionBroker();

    @Getter
    private final MockingAttributeBroker mockingAttributeBroker = new MockingAttributeBroker();

    // Coverage configuration
    private String  testIdentifier;
    private Path    coverageOutputPath;
    private boolean coverageFileWriteEnabled = true;
    private boolean lowLatencyMode           = true;

    private SaplTestFixture(boolean singleTestMode) {
        this.singleTestMode = singleTestMode;
    }

    /**
     * Creates a test fixture for single policy/policy set testing.
     * <p>
     * Single test mode:
     * <ul>
     * <li>Only one document (policy or policy set) allowed</li>
     * <li>Uses ONLY_ONE_APPLICABLE combining algorithm</li>
     * <li>Errors on second withPolicy* call</li>
     * <li>Errors on withCombiningAlgorithm call</li>
     * <li>Errors if no policy loaded at whenDecide</li>
     * </ul>
     *
     * @return a new fixture in single test mode
     */
    public static SaplTestFixture createSingleTest() {
        return new SaplTestFixture(true);
    }

    /**
     * Creates a test fixture for integration testing with multiple policies.
     * <p>
     * Integration test mode:
     * <ul>
     * <li>Multiple documents allowed</li>
     * <li>Combining algorithm required (from security file, bundle, or
     * explicit)</li>
     * <li>No policy is valid (tests empty PDP behavior)</li>
     * <li>Errors if no combining algorithm defined at whenDecide</li>
     * </ul>
     *
     * @return a new fixture in integration test mode
     */
    public static SaplTestFixture createIntegrationTest() {
        return new SaplTestFixture(false);
    }

    /**
     * Adds an inline policy document.
     * <p>
     * In single test mode, only one document is allowed and subsequent calls will
     * throw.
     * The document is parsed immediately and errors are reported at call time.
     *
     * @param policyDocument the SAPL policy or policy set source code
     * @return this fixture for chaining
     * @throws IllegalStateException if in single test mode and a policy is already
     * loaded
     */
    public SaplTestFixture withPolicy(@NonNull String policyDocument) {
        validatePolicyAddition();
        policyDocuments.add(policyDocument);
        return this;
    }

    /**
     * Adds a policy document with its file path for coverage reporting.
     * <p>
     * The coverage of the document compiled from this source is reported for the
     * file path.
     *
     * @param policyDocument the SAPL policy source code
     * @param filePath the file path for coverage reporting
     * @return this fixture for chaining
     */
    public SaplTestFixture withPolicy(@NonNull String policyDocument, @NonNull String filePath) {
        validatePolicyAddition();
        policyDocuments.add(policyDocument);
        filePathsBySource.put(policyDocument, filePath);
        return this;
    }

    /**
     * Registers a file path for a policy document for coverage reporting.
     * <p>
     * Use this after loading a policy with {@link #withPolicy(String)} when you
     * want the coverage report to link to the source file. The policy name is
     * extracted from the policy/policy set name in the SAPL source.
     *
     * @param policyName the name of the policy (from "policy name" or "set name")
     * @param filePath the file path for coverage reporting
     * @return this fixture for chaining
     */
    public SaplTestFixture withPolicyFilePath(@NonNull String policyName, @NonNull String filePath) {
        policyFilePaths.put(policyName, filePath);
        return this;
    }

    /**
     * Adds a policy document from a file path.
     *
     * @param filePath the path to the .sapl file
     * @return this fixture for chaining
     * @throws IllegalStateException if in single test mode and a policy is already
     * loaded
     * @throws IllegalStateException if the file cannot be read
     */
    public SaplTestFixture withPolicyFromFile(@NonNull String filePath) {
        try {
            return withPolicy(Files.readString(Path.of(filePath)), filePath);
        } catch (IOException e) {
            throw new IllegalStateException(ERROR_FAILED_READ_POLICY_FILE.formatted(filePath), e);
        }
    }

    /**
     * Adds a policy document from a classpath resource.
     *
     * @param resourcePath the classpath resource path
     * @return this fixture for chaining
     * @throws IllegalStateException if in single test mode and a policy is already
     * loaded
     * @throws IllegalStateException if the resource cannot be read
     */
    public SaplTestFixture withPolicyFromResource(@NonNull String resourcePath) {
        try (InputStream is = Thread.currentThread().getContextClassLoader()
                .getResourceAsStream(stripLeadingSlash(resourcePath))) {
            if (is == null) {
                throw new IllegalStateException(ERROR_RESOURCE_NOT_FOUND.formatted(resourcePath));
            }
            // The resource path without a leading slash is the file path for SonarQube.
            return withPolicy(new String(is.readAllBytes(), StandardCharsets.UTF_8), stripLeadingSlash(resourcePath));
        } catch (IOException e) {
            throw new IllegalStateException(ERROR_FAILED_READ_POLICY_RESOURCE.formatted(resourcePath), e);
        }
    }

    /**
     * Loads a complete PDP configuration from a directory.
     * <p>
     * Loads all .sapl files and pdp.json (if present) from the directory.
     * The combining algorithm and variables are taken from pdp.json.
     *
     * @param directoryPath the path to the directory containing policies and
     * pdp.json
     * @return this fixture for chaining
     * @throws IllegalStateException if in single test mode
     */
    public SaplTestFixture withConfigurationFromDirectory(@NonNull String directoryPath) {
        if (singleTestMode) {
            throw new IllegalStateException(ERROR_CONFIG_FROM_DIR_NOT_ALLOWED_IN_SINGLE_TEST);
        }
        loadedConfiguration = loadConfigurationFromDirectory(Path.of(directoryPath));
        return this;
    }

    /**
     * Loads a complete PDP configuration from classpath resources.
     * <p>
     * Loads all .sapl files and pdp.json (if present) from the resource path.
     * The combining algorithm and variables are taken from pdp.json.
     *
     * @param resourcePath the classpath resource path
     * @return this fixture for chaining
     * @throws IllegalStateException if in single test mode
     */
    public SaplTestFixture withConfigurationFromResources(@NonNull String resourcePath) {
        if (singleTestMode) {
            throw new IllegalStateException(ERROR_CONFIG_FROM_RES_NOT_ALLOWED_IN_SINGLE_TEST);
        }
        loadedConfiguration = loadConfigurationFromResources(resourcePath);
        return this;
    }

    /**
     * Loads PDP configuration (combining algorithm, variables) from a pdp.json
     * file.
     * <p>
     * This only loads the configuration metadata, not policies. Use withPolicy*
     * methods
     * to load policies separately.
     *
     * @param filePath the path to pdp.json
     * @return this fixture for chaining
     * @throws IllegalStateException if in single test mode
     */
    public SaplTestFixture withConfigFile(@NonNull String filePath) {
        if (singleTestMode) {
            throw new IllegalStateException(ERROR_CONFIG_FILE_NOT_ALLOWED_IN_SINGLE_TEST);
        }
        loadedConfiguration = loadPdpJsonFromFile(Path.of(filePath));
        return this;
    }

    /**
     * Loads PDP configuration from a pdp.json classpath resource.
     *
     * @param resourcePath the classpath resource path to pdp.json
     * @return this fixture for chaining
     * @throws IllegalStateException if in single test mode
     */
    public SaplTestFixture withConfigFileFromResource(@NonNull String resourcePath) {
        if (singleTestMode) {
            throw new IllegalStateException(ERROR_CONFIG_FILE_FROM_RES_NOT_ALLOWED);
        }
        loadedConfiguration = loadPdpJsonFromResource(resourcePath);
        return this;
    }

    /**
     * Loads policies from a bundle file without signature verification.
     * <p>
     * Use this for test bundles that are not signed.
     *
     * @param filePath the path to the .saplbundle file
     * @return this fixture for chaining
     * @throws IllegalStateException if in single test mode
     */
    public SaplTestFixture withBundle(@NonNull String filePath) {
        if (singleTestMode) {
            throw new IllegalStateException(ERROR_BUNDLE_NOT_ALLOWED_IN_SINGLE_TEST);
        }
        loadedConfiguration = BundleParser.parse(Path.of(filePath), "test", noSignatureVerification());
        return this;
    }

    /**
     * Loads policies from a bundle classpath resource without signature
     * verification.
     *
     * @param resourcePath the classpath resource path to the .saplbundle file
     * @return this fixture for chaining
     * @throws IllegalStateException if in single test mode
     */
    public SaplTestFixture withBundleFromResource(@NonNull String resourcePath) {
        if (singleTestMode) {
            throw new IllegalStateException(ERROR_BUNDLE_NOT_ALLOWED_IN_SINGLE_TEST);
        }
        try (InputStream is = Thread.currentThread().getContextClassLoader()
                .getResourceAsStream(stripLeadingSlash(resourcePath))) {
            if (is == null) {
                throw new IllegalStateException(ERROR_BUNDLE_RESOURCE_NOT_FOUND.formatted(resourcePath));
            }
            loadedConfiguration = BundleParser.parse(is, "test", noSignatureVerification());
        } catch (IOException e) {
            throw new IllegalStateException(ERROR_FAILED_READ_BUNDLE_RESOURCE.formatted(resourcePath), e);
        }
        return this;
    }

    /**
     * Loads policies from a bundle file with signature verification.
     * <p>
     * Use this for production bundles that require signature verification.
     *
     * @param filePath the path to the .saplbundle file
     * @param securityPolicy the security policy for signature verification
     * @return this fixture for chaining
     * @throws IllegalStateException if in single test mode
     */
    public SaplTestFixture withVerifiedBundle(@NonNull String filePath, @NonNull BundleSecurityPolicy securityPolicy) {
        if (singleTestMode) {
            throw new IllegalStateException(ERROR_VERIFIED_BUNDLE_NOT_ALLOWED_IN_SINGLE_TEST);
        }
        loadedConfiguration = BundleParser.parse(Path.of(filePath), "test", securityPolicy);
        return this;
    }

    /**
     * Loads policies from a bundle classpath resource with signature verification.
     *
     * @param resourcePath the classpath resource path to the .saplbundle file
     * @param securityPolicy the security policy for signature verification
     * @return this fixture for chaining
     * @throws IllegalStateException if in single test mode
     */
    public SaplTestFixture withVerifiedBundleFromResource(@NonNull String resourcePath,
            @NonNull BundleSecurityPolicy securityPolicy) {
        if (singleTestMode) {
            throw new IllegalStateException(ERROR_VERIFIED_BUNDLE_RES_NOT_ALLOWED);
        }
        try (InputStream is = Thread.currentThread().getContextClassLoader()
                .getResourceAsStream(stripLeadingSlash(resourcePath))) {
            if (is == null) {
                throw new IllegalStateException(ERROR_BUNDLE_RESOURCE_NOT_FOUND.formatted(resourcePath));
            }
            loadedConfiguration = BundleParser.parse(is, "test", securityPolicy);
        } catch (IOException e) {
            throw new IllegalStateException(ERROR_FAILED_READ_BUNDLE_RESOURCE.formatted(resourcePath), e);
        }
        return this;
    }

    /**
     * Sets the combining algorithm for policy evaluation.
     * <p>
     * Not allowed in single test mode (always uses ONLY_ONE_APPLICABLE).
     *
     * @param algorithm the combining algorithm
     * @return this fixture for chaining
     * @throws IllegalStateException if in single test mode
     */
    public SaplTestFixture withCombiningAlgorithm(@NonNull CombiningAlgorithm algorithm) {
        if (singleTestMode) {
            throw new IllegalStateException(ERROR_COMBINING_ALG_NOT_ALLOWED_IN_SINGLE_TEST);
        }
        this.combiningAlgorithm = algorithm;
        return this;
    }

    /**
     * Sets a custom function broker.
     * <p>
     * The mocking broker will wrap this broker, so unmocked functions delegate to
     * it.
     *
     * @param functionBroker the function broker to use
     * @return this fixture for chaining
     */
    public SaplTestFixture withFunctionBroker(@NonNull FunctionBroker functionBroker) {
        this.customFunctionBroker = functionBroker;
        return this;
    }

    /**
     * Sets a custom attribute broker.
     * <p>
     * The mocking broker will wrap this broker, so unmocked attributes delegate to
     * it.
     *
     * @param attributeBroker the attribute broker to use
     * @return this fixture for chaining
     */
    public SaplTestFixture withAttributeBroker(@NonNull AttributeBroker attributeBroker) {
        this.customAttributeBroker = attributeBroker;
        return this;
    }

    /**
     * Sets a custom JsonMapper for JSON processing.
     * <p>
     * Use this when the policies under test require specific JsonMapper
     * configuration, such as custom serializers or date formats.
     *
     * @param jsonMapper the JsonMapper to use
     * @return this fixture for chaining
     */
    public SaplTestFixture withJsonMapper(@NonNull JsonMapper jsonMapper) {
        this.jsonMapper = jsonMapper;
        return this;
    }

    /**
     * Sets a custom Clock for time-based operations.
     * <p>
     * Use this to control the time seen by policies during testing. A fixed clock
     * is particularly useful for testing time-dependent policies deterministically.
     *
     * @param clock the Clock to use
     * @return this fixture for chaining
     */
    public SaplTestFixture withClock(@NonNull Clock clock) {
        this.clock = clock;
        return this;
    }

    /**
     * Sets an identifier for this test, used in coverage reports.
     * <p>
     * The identifier helps correlate coverage data with specific tests
     * in reports. For DSL-based tests, this is typically set automatically
     * to "requirementName &gt; scenarioName".
     *
     * @param identifier the test identifier (e.g.,
     * "AdminAccessTests::testPermitForAdmin")
     * @return this fixture for chaining
     */
    public SaplTestFixture withTestIdentifier(@NonNull String identifier) {
        this.testIdentifier = identifier;
        return this;
    }

    /**
     * Sets the output directory for coverage data.
     * <p>
     * Coverage data is written as JSON Lines files to this directory.
     * If not set, defaults to "target/sapl-coverage".
     *
     * @param outputPath the directory path for coverage files
     * @return this fixture for chaining
     */
    public SaplTestFixture withCoverageOutput(@NonNull Path outputPath) {
        this.coverageOutputPath = outputPath;
        return this;
    }

    /**
     * Disables writing coverage data to files.
     * <p>
     * Coverage is still collected and returned from {@code verify()},
     * but no files are written to disk. Use this for programmatic
     * test execution where results are processed directly (e.g., PAP server).
     *
     * @return this fixture for chaining
     */
    public SaplTestFixture withCoverageFileWriteDisabled() {
        this.coverageFileWriteEnabled = false;
        return this;
    }

    /**
     * Sets the compiler's low-latency mode for this fixture's PDP.
     * <p>
     * Default is {@code true}, matching the production PDP default. The
     * coverage voter compiles to {@code Eager} (full body walk per round,
     * gathers complete attribute dependency set in one pass) when {@code true} and
     * to {@code Lazy} (source-order short-circuit on first FALSE/error)
     * when {@code false}. Tests that assert source-order short-circuit
     * semantics on attribute subscriptions must opt out by passing
     * {@code false}. The default mirrors what production users observe.
     *
     * @param lowLatencyMode {@code true} for Eager (default,
     * production parity), {@code false} for Lazy
     * @return this fixture for chaining
     */
    public SaplTestFixture withLowLatencyMode(boolean lowLatencyMode) {
        this.lowLatencyMode = lowLatencyMode;
        return this;
    }

    /**
     * Registers a function library instance.
     * <p>
     * The instance's class must be annotated with {@code @FunctionLibrary} and
     * carry methods annotated with {@code @Function}.
     *
     * @param libraryInstance the function library instance
     * @return this fixture for chaining
     */
    public SaplTestFixture withFunctionLibrary(@NonNull Object libraryInstance) {
        functionLibraries.add(libraryInstance);
        return this;
    }

    /**
     * Registers the default function libraries that ship with SAPL.
     * <p>
     * This is a convenience method that loads the most commonly used function
     * libraries:
     * <ul>
     * <li>{@link StandardFunctionLibrary}: standard utility functions</li>
     * <li>{@link TemporalFunctionLibrary}: date/time functions</li>
     * <li>{@link FilterFunctionLibrary}: filter and blacken functions</li>
     * <li>{@link ArrayFunctionLibrary}: array manipulation functions</li>
     * </ul>
     *
     * @return this fixture for chaining
     */
    public SaplTestFixture withDefaultFunctionLibraries() {
        functionLibraries.addAll(DEFAULT_FUNCTION_LIBRARIES);
        return this;
    }

    /**
     * Registers a policy information point (PIP).
     * <p>
     * The PIP must have methods annotated with {@code @Attribute} or
     * {@code @EnvironmentAttribute}.
     *
     * @param pip the policy information point instance
     * @return this fixture for chaining
     */
    public SaplTestFixture withPolicyInformationPoint(@NonNull Object pip) {
        policyInformationPoints.add(pip);
        return this;
    }

    /**
     * Mocks a function to return the specified values.
     * <p>
     * If multiple values are provided, they are returned in sequence with the last
     * value repeated indefinitely.
     *
     * @param functionName fully qualified name (e.g., "time.dayOfWeek")
     * @param arguments argument matchers created via {@code args()}
     * @param returnValues one or more values to return
     * @return this fixture for chaining
     */
    public SaplTestFixture givenFunction(@NonNull String functionName, @NonNull Parameters arguments,
            @NonNull Value... returnValues) {
        mockingFunctionBroker.mock(functionName, arguments, returnValues);
        return this;
    }

    /**
     * Mocks an environment attribute with an initial value.
     *
     * @param mockId unique identifier for this mock (used for emit)
     * @param attributeName fully qualified name (e.g., "time.now")
     * @param arguments argument matchers created via {@code args()}
     * @param initialValue value to emit immediately
     * @return this fixture for chaining
     */
    public SaplTestFixture givenEnvironmentAttribute(@NonNull String mockId, @NonNull String attributeName,
            @NonNull Parameters arguments, @NonNull Value initialValue) {
        mockingAttributeBroker.mockEnvironmentAttribute(mockId, attributeName, arguments, initialValue);
        return this;
    }

    /**
     * Mocks an environment attribute without an initial value.
     * <p>
     * The attribute stream will only emit when {@code emit(mockId, value)} is
     * called
     * after {@code whenDecide()}.
     *
     * @param mockId unique identifier for this mock (used for emit)
     * @param attributeName fully qualified name (e.g., "time.now")
     * @param arguments argument matchers created via {@code args()}
     * @return this fixture for chaining
     */
    public SaplTestFixture givenEnvironmentAttribute(@NonNull String mockId, @NonNull String attributeName,
            @NonNull Parameters arguments) {
        mockingAttributeBroker.mockEnvironmentAttribute(mockId, attributeName, arguments);
        return this;
    }

    /**
     * Mocks a regular (entity-based) attribute with an initial value.
     *
     * @param mockId unique identifier for this mock (used for emit)
     * @param attributeName fully qualified name
     * @param entityMatcher matcher for the entity value
     * @param arguments argument matchers created via {@code args()}
     * @param initialValue value to emit immediately
     * @return this fixture for chaining
     */
    public SaplTestFixture givenAttribute(@NonNull String mockId, @NonNull String attributeName,
            @NonNull ArgumentMatcher entityMatcher, @NonNull Parameters arguments, @NonNull Value initialValue) {
        mockingAttributeBroker.mockAttribute(mockId, attributeName, entityMatcher, arguments, initialValue);
        return this;
    }

    /**
     * Mocks a regular (entity-based) attribute without an initial value.
     *
     * @param mockId unique identifier for this mock (used for emit)
     * @param attributeName fully qualified name
     * @param entityMatcher matcher for the entity value
     * @param arguments argument matchers created via {@code args()}
     * @return this fixture for chaining
     */
    public SaplTestFixture givenAttribute(@NonNull String mockId, @NonNull String attributeName,
            @NonNull ArgumentMatcher entityMatcher, @NonNull Parameters arguments) {
        mockingAttributeBroker.mockAttribute(mockId, attributeName, entityMatcher, arguments);
        return this;
    }

    /**
     * Registers a variable in the evaluation context.
     * <p>
     * If a variable with the same name already exists, it will be overwritten.
     * This allows scenario-level variables to override requirement-level variables.
     * <p>
     * Variable names cannot be reserved identifiers (subject, action, resource,
     * environment) as these refer to authorization subscription fields.
     *
     * @param name the variable name
     * @param value the variable value
     * @return this fixture for chaining
     * @throws IllegalArgumentException if the variable name is a reserved
     * identifier
     */
    public SaplTestFixture givenVariable(@NonNull String name, @NonNull Value value) {
        if (ReservedIdentifiers.RESERVED_IDENTIFIERS.contains(name)) {
            throw new IllegalArgumentException(
                    ERROR_RESERVED_VARIABLE_NAME.formatted(name, ReservedIdentifiers.SUBSCRIPTION_IDENTIFIERS));
        }
        variables.put(name, value);
        return this;
    }

    /**
     * Registers a secret in the evaluation context.
     * <p>
     * Secrets are only accessible to PIPs, not policies. This protects against
     * accidental leakage through misconfigured policies or logging.
     * <p>
     * If a secret with the same name already exists, it will be overwritten.
     * This allows scenario-level secrets to override requirement-level secrets.
     * <p>
     * Unlike variables, secret names are not checked against reserved identifiers
     * since policies cannot access secrets directly.
     *
     * @param name the secret name
     * @param value the secret value
     * @return this fixture for chaining
     */
    public SaplTestFixture givenSecret(@NonNull String name, @NonNull Value value) {
        secrets.put(name, value);
        return this;
    }

    /**
     * Submits an authorization subscription for evaluation and returns the decision
     * result.
     * <p>
     * This assembles the PDP with all configured policies, brokers, and mocks, then
     * evaluates the subscription.
     *
     * @param subscription the authorization subscription to evaluate
     * @return a DecisionResult for asserting on decisions and emitting to attribute
     * streams
     * @throws IllegalStateException if configuration is invalid (e.g., no policy in
     * single mode,
     * no algorithm in integration mode)
     */
    public DecisionResult whenDecide(@NonNull AuthorizationSubscription subscription) {
        validateBeforeDecide();

        val effectiveMapper = jsonMapper != null ? jsonMapper : JsonMapper.builder().build();
        val effectiveClock  = clock != null ? clock : Clock.systemUTC();
        val pdpBuilder      = PolicyDecisionPointBuilder.withoutDefaults(effectiveMapper).withClock(effectiveClock);

        configureFunctionBroker();
        configureAttributeStore();
        pdpBuilder.withPolicyInformationPoints(policyInformationPoints);

        val effectivePolicies = resolvePolicies();
        val components        = buildPdpComponents(pdpBuilder, effectivePolicies);
        val coverageContext   = createCoverageContext();
        components.pdpVoterSource().getCurrentConfiguration(PDP_ID).ifPresent(pdp -> coverageContext.accumulator()
                .registerDocuments(pdp.coverageVoter().documents(), filePathsBySource));

        return createDecisionResult(subscription, components, coverageContext);
    }

    private void configureFunctionBroker() {
        var functionBrokerDelegate = customFunctionBroker;
        if (functionBrokerDelegate == null) {
            functionBrokerDelegate = buildDefaultFunctionBroker();
        }
        mockingFunctionBroker.setDelegate(functionBrokerDelegate);
    }

    private DefaultFunctionBroker buildDefaultFunctionBroker() {
        val defaultBroker = new DefaultFunctionBroker();
        for (val library : functionLibraries) {
            defaultBroker.load(library);
        }
        return defaultBroker;
    }

    private void configureAttributeStore() {
        if (customAttributeBroker != null) {
            mockingAttributeBroker.setDelegate(customAttributeBroker);
        } else if (!policyInformationPoints.isEmpty()) {
            mockingAttributeBroker.setDelegate(buildAttributeStoreFromPips());
        }
    }

    private PolicyInformationPointAttributeBroker buildAttributeStoreFromPips() {
        val attributeBroker = new PolicyInformationPointAttributeBroker();
        for (val pip : policyInformationPoints) {
            attributeBroker.load(pip);
        }
        return attributeBroker;
    }

    private PDPComponents buildPdpComponents(PolicyDecisionPointBuilder pdpBuilder, List<String> effectivePolicies) {
        val effectiveAlgorithm = resolveAlgorithm();
        val effectiveVariables = resolveVariables();
        val effectiveSecrets   = resolveSecrets();
        val pdpData            = new PdpData(toObjectValue(effectiveVariables), toObjectValue(effectiveSecrets));
        val compilerOptions    = ObjectValue.builder().put(COMPILER_OPTION_LOW_LATENCY_MODE, Value.of(lowLatencyMode))
                .build();
        val configuration      = new PDPConfiguration(PDP_ID, "test-security-" + System.currentTimeMillis(),
                effectiveAlgorithm, compilerOptions, effectivePolicies, pdpData);

        return pdpBuilder.withFunctionBroker(mockingFunctionBroker).withAttributeBroker(mockingAttributeBroker)
                .withNoRepositories().withConfiguration(configuration).build();
    }

    private ObjectValue toObjectValue(Map<String, Value> map) {
        if (map.isEmpty()) {
            return Value.EMPTY_OBJECT;
        }
        val builder = ObjectValue.builder();
        map.forEach(builder::put);
        return builder.build();
    }

    private CoverageContext createCoverageContext() {
        val effectiveTestId     = testIdentifier != null ? testIdentifier : generateTestIdentifier();
        val coverageAccumulator = new CoverageAccumulator(effectiveTestId);
        coverageAccumulator.registerPolicyFilePaths(policyFilePaths);

        val outputPath     = coverageOutputPath != null ? coverageOutputPath : Path.of("target", "sapl-coverage");
        val coverageWriter = new CoverageWriter(outputPath);

        return new CoverageContext(coverageAccumulator, coverageWriter);
    }

    private record CoverageContext(CoverageAccumulator accumulator, CoverageWriter writer) {}

    private DecisionResult createDecisionResult(AuthorizationSubscription subscription, PDPComponents components,
            CoverageContext coverageContext) {
        val blockingPdp            = new MultiplexingBlockingPolicyDecisionPoint(components.pdpVoterSource(),
                components.attributeBroker(), new ThreadLocalRandomIdFactory());
        val voteWithCoverageStream = blockingPdp.decideWithCoverage(subscription, PDP_ID);

        return new DecisionResult(voteWithCoverageStream, mockingAttributeBroker, components,
                coverageContext.accumulator(), coverageContext.writer(), coverageFileWriteEnabled);
    }

    private String generateTestIdentifier() {
        // Try to infer test identifier from call stack
        // First pass: look for test classes (ending with Test or Tests)
        val stackTrace = Thread.currentThread().getStackTrace();
        for (val element : stackTrace) {
            val className = element.getClassName();
            if (isTestClass(className) && isNotAnInternalMethod(element.getMethodName())) {
                return getSimpleClassName(className) + "::" + element.getMethodName();
            }
        }
        // Second pass: look for any non-traced class
        for (val element : stackTrace) {
            val className = element.getClassName();
            if (!isInternalPackage(className) && isNotAnInternalMethod(element.getMethodName())) {
                return getSimpleClassName(className) + "::" + element.getMethodName();
            }
        }
        return "test-" + System.currentTimeMillis();
    }

    private boolean isTestClass(String className) {
        return className.endsWith("Test") || className.endsWith("Tests") || className.contains("Test$");
    }

    private boolean isInternalPackage(String className) {
        return className.startsWith("io.sapl.test.") || className.startsWith("java.") || className.startsWith("jdk.")
                || className.startsWith("sun.") || className.startsWith("reactor.")
                || className.startsWith("org.junit.") || className.startsWith("org.mockito.");
    }

    private boolean isNotAnInternalMethod(String methodName) {
        return !"invoke".equals(methodName) && !"invoke0".equals(methodName) && !"invokeStatic".equals(methodName)
                && !"access$".equals(methodName.substring(0, Math.min(7, methodName.length())));
    }

    private String getSimpleClassName(String fullClassName) {
        val lastDot = fullClassName.lastIndexOf('.');
        return lastDot >= 0 ? fullClassName.substring(lastDot + 1) : fullClassName;
    }

    private void validatePolicyAddition() {
        if (singleTestMode && !policyDocuments.isEmpty()) {
            throw new IllegalStateException(ERROR_SINGLE_TEST_ONLY_ONE_POLICY);
        }
        if (loadedConfiguration != null) {
            throw new IllegalStateException(ERROR_CANNOT_ADD_POLICY_CONFIG_ALREADY_LOADED);
        }
    }

    private void validateBeforeDecide() {
        if (singleTestMode) {
            if (policyDocuments.isEmpty() && loadedConfiguration == null) {
                throw new IllegalStateException(ERROR_SINGLE_TEST_REQUIRES_EXACTLY_ONE_POLICY);
            }
        } else {
            // Integration test mode
            if (combiningAlgorithm == null && loadedConfiguration == null) {
                throw new IllegalStateException(ERROR_INTEGRATION_TEST_REQUIRES_COMBINING_ALG);
            }
        }
    }

    private CombiningAlgorithm resolveAlgorithm() {
        if (singleTestMode) {
            return new CombiningAlgorithm(UNIQUE, ABSTAIN, PROPAGATE);
        }
        if (combiningAlgorithm != null) {
            return combiningAlgorithm;
        }
        if (loadedConfiguration != null && loadedConfiguration.combiningAlgorithm() != null) {
            return loadedConfiguration.combiningAlgorithm();
        }
        throw new IllegalStateException(ERROR_NO_COMBINING_ALGORITHM_SPECIFIED);
    }

    private Map<String, Value> resolveVariables() {
        val result = new HashMap<String, Value>();
        if (loadedConfiguration != null && loadedConfiguration.data() != null
                && loadedConfiguration.data().variables() != null) {
            result.putAll(loadedConfiguration.data().variables());
        }
        result.putAll(variables);
        return result;
    }

    private Map<String, Value> resolveSecrets() {
        val result = new HashMap<String, Value>();
        if (loadedConfiguration != null && loadedConfiguration.data() != null
                && loadedConfiguration.data().secrets() != null) {
            result.putAll(loadedConfiguration.data().secrets().expose());
        }
        result.putAll(secrets);
        return result;
    }

    private List<String> resolvePolicies() {
        if (loadedConfiguration != null && loadedConfiguration.saplDocuments() != null) {
            val result = new ArrayList<>(loadedConfiguration.saplDocuments());
            result.addAll(policyDocuments);
            return result;
        }
        return policyDocuments;
    }

    private PDPConfiguration loadConfigurationFromDirectory(Path directoryPath) {
        return PDPConfigurationLoader.loadFromDirectory(directoryPath, "test");
    }

    private PDPConfiguration loadPdpJsonFromFile(Path filePath) {
        try {
            val content = Files.readString(filePath);
            return PDPConfigurationLoader.loadFromContent(content, Map.of(), "test", filePath.toString());
        } catch (IOException e) {
            throw new IllegalStateException(ERROR_FAILED_READ_PDP_JSON_FROM.formatted(filePath), e);
        }
    }

    private PDPConfiguration loadPdpJsonFromResource(String resourcePath) {
        try (InputStream is = Thread.currentThread().getContextClassLoader()
                .getResourceAsStream(stripLeadingSlash(resourcePath))) {
            if (is == null) {
                throw new IllegalStateException(ERROR_RESOURCE_NOT_FOUND.formatted(resourcePath));
            }
            val content = new String(is.readAllBytes(), StandardCharsets.UTF_8);
            return PDPConfigurationLoader.loadFromContent(content, Map.of(), "test", resourcePath);
        } catch (IOException e) {
            throw new IllegalStateException(ERROR_FAILED_READ_PDP_JSON_RESOURCE.formatted(resourcePath), e);
        }
    }

    private PDPConfiguration loadConfigurationFromResources(String resourcePath) {
        val    normalizedPath = normalizeResourcePath(resourcePath);
        val    saplFiles      = new HashMap<String, String>();
        String pdpJson        = null;

        try (var scanResult = new ClassGraph().enableNonSystemModules().enableClasspath().acceptPaths(normalizedPath)
                .scan()) {
            for (val resource : scanResult.getAllResources()) {
                val relativePath = getRelativePath(resource.getPath(), normalizedPath);
                // Only process root-level files, skip subdirectories
                if (!relativePath.contains("/")) {
                    if ("pdp.json".equals(relativePath)) {
                        pdpJson = readResource(resource);
                    } else if (relativePath.endsWith(".sapl")) {
                        saplFiles.put(relativePath, readResource(resource));
                    }
                }
            }
        }

        return PDPConfigurationLoader.loadFromContent(pdpJson, saplFiles, "test", "/" + normalizedPath);
    }

    private String normalizeResourcePath(String path) {
        var normalized = path;
        if (normalized.startsWith("/")) {
            normalized = normalized.substring(1);
        }
        if (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized;
    }

    private String stripLeadingSlash(String path) {
        return path.startsWith("/") ? path.substring(1) : path;
    }

    private String getRelativePath(String fullPath, String basePath) {
        if (fullPath.startsWith(basePath + "/")) {
            return fullPath.substring(basePath.length() + 1);
        }
        if (fullPath.startsWith(basePath)) {
            return fullPath.substring(basePath.length());
        }
        return fullPath;
    }

    private String readResource(Resource resource) {
        try {
            return new String(resource.load(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException(ERROR_FAILED_READ_RESOURCE.formatted(resource.getPath()), e);
        }
    }

    private static BundleSecurityPolicy noSignatureVerification() {
        return BundleSecurityPolicy.builder().disableSignatureVerification().build();
    }

    /**
     * Marker interface for argument matchers.
     * <p>
     * Create instances using
     * {@link Matchers#args(MockingFunctionBroker.ArgumentMatcher...)}.
     */
    public interface Parameters {
        // Marker interface
    }

    /**
     * Result of a policy decision providing step-by-step verification.
     * <p>
     * Each expect/then method adds an action to a queue. Terminal
     * {@link #verify()} drives the underlying {@link Stream} of
     * coverage-instrumented decisions, executing each action in order
     * against the next emission or against the mock attribute broker.
     *
     * <pre>{@code
     * fixture.whenDecide(subscription).expectPermit().thenEmit("timeMock", newValue).expectDeny().verify();
     * }</pre>
     * <p>
     * Coverage data is automatically collected during verification and written
     * to disk when {@link #verify()} completes.
     */
    public static class DecisionResult {

        static final String ERROR_DECISION_NOT_EQUAL               = "Expected: %s%nActual:   %s";
        static final String ERROR_DECISION_NOT_MATCHING            = "Expected: %s%nActual:   %s%nReason:   %s";
        static final String ERROR_DECISION_NOT_MATCHING_PREDICATE  = "Decision did not match predicate.%nActual: %s";
        static final String ERROR_FIELD_NOT_MATCHING               = "The field '%s' of the %s does not match %s.";
        static final String ERROR_PART_NOT_MATCHING                = "The %s does not match %s.";
        static final String ERROR_STREAM_COMPLETED_BEFORE_DECISION = "Stream completed before expected decision arrived.";
        static final String ERROR_TIMEOUT_AWAITING_DECISION        = "Timed out awaiting the expected decision. The decision stream stayed open but never emitted within the timeout.";
        static final String ERROR_TIMEOUT_BEFORE_DECISION          = "Timeout reached before expected decision arrived.";

        static final String EXPECTED_PREDICATE = "A decision matching a predicate.";

        private static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(10);

        private final Stream<VoteWithCoverage>    voteWithCoverageStream;
        private final List<Action>                actions        = new ArrayList<>();
        private final MockingAttributeBroker      attributeBroker;
        private final PDPComponents               components;
        private final CoverageAccumulator         coverageAccumulator;
        private final CoverageWriter              coverageWriter;
        private final boolean                     coverageFileWriteEnabled;
        private final AtomicReference<TracedVote> lastTracedVote = new AtomicReference<>();
        private int                               decisionsReceived;

        DecisionResult(Stream<VoteWithCoverage> voteWithCoverageStream,
                MockingAttributeBroker attributeBroker,
                PDPComponents components,
                CoverageAccumulator coverageAccumulator,
                CoverageWriter coverageWriter,
                boolean coverageFileWriteEnabled) {
            this.voteWithCoverageStream   = voteWithCoverageStream;
            this.attributeBroker          = attributeBroker;
            this.components               = components;
            this.coverageAccumulator      = coverageAccumulator;
            this.coverageWriter           = coverageWriter;
            this.coverageFileWriteEnabled = coverageFileWriteEnabled;
        }

        /**
         * Expects the next decision to match the given decision exactly.
         *
         * @param expected the expected decision
         * @return this decision result for chaining
         */
        public DecisionResult expectDecision(@NonNull AuthorizationDecision expected) {
            val checks      = List.of(
                    new Check(Part.DECISION, null, expected.decision().name(), null,
                            actual -> actual.decision() == expected.decision()),
                    new Check(Part.OBLIGATION, null, expected.obligations().toString(), null,
                            actual -> expected.obligations().equals(actual.obligations())),
                    new Check(Part.ADVICE, null, expected.advice().toString(), null,
                            actual -> expected.advice().equals(actual.advice())),
                    new Check(Part.RESOURCE, null, expected.resource().toString(), null,
                            actual -> expected.resource().equals(actual.resource())));
            val expectation = new DecisionExpectation(expected.toString(), null, checks);
            actions.add(new ExpectDecision(expectation.expected(), null, expected::equals, expectation::mismatches,
                    actual -> ERROR_DECISION_NOT_EQUAL.formatted(expected, actual)));
            return this;
        }

        /**
         * Expects the next decision to match the given matcher.
         *
         * @param matcher the matcher for the next decision
         * @return this decision result for chaining
         */
        public DecisionResult expectDecisionMatches(@NonNull DecisionMatcher matcher) {
            val expectation = matcher.expectation();
            actions.add(new ExpectDecision(expectation.expected(), null, matcher::test, expectation::mismatches,
                    actual -> ERROR_DECISION_NOT_MATCHING.formatted(matcher.describe(), actual,
                            matcher.describeMismatch(actual))));
            return this;
        }

        /**
         * Expects the next decision to meet every check of an expectation. A
         * decision that misses a check fails with the checks it missed.
         *
         * @param expectation the checks of the next decision
         * @return this decision result for chaining
         */
        public DecisionResult expectDecision(@NonNull DecisionExpectation expectation) {
            actions.add(new ExpectDecision(expectation.expected(), expectation.location(), expectation::isMetBy,
                    expectation::mismatches, actual -> ERROR_DECISION_NOT_MATCHING.formatted(expectation.expected(),
                            actual, reasons(expectation.mismatches(actual)))));
            return this;
        }

        /**
         * Expects the next decision to match the given predicate.
         * <p>
         * Flexible variant for custom matching logic that doesn't fit the
         * DecisionMatcher fluent API.
         *
         * @param predicate the predicate the next decision must satisfy
         * @return this decision result for chaining
         */
        public DecisionResult expectDecisionMatches(@NonNull Predicate<AuthorizationDecision> predicate) {
            actions.add(new ExpectDecision(EXPECTED_PREDICATE, null, predicate, actual -> List.of(),
                    ERROR_DECISION_NOT_MATCHING_PREDICATE::formatted));
            return this;
        }

        /**
         * Expects the next decision to be PERMIT.
         *
         * @return this decision result for chaining
         */
        public DecisionResult expectPermit() {
            return expectDecisionMatches(Matchers.isPermit());
        }

        /**
         * Expects the next decision to be DENY.
         *
         * @return this decision result for chaining
         */
        public DecisionResult expectDeny() {
            return expectDecisionMatches(Matchers.isDeny());
        }

        /**
         * Expects the next decision to be INDETERMINATE.
         *
         * @return this decision result for chaining
         */
        public DecisionResult expectIndeterminate() {
            return expectDecisionMatches(Matchers.isIndeterminate());
        }

        /**
         * Expects the next decision to be NOT_APPLICABLE.
         *
         * @return this decision result for chaining
         */
        public DecisionResult expectNotApplicable() {
            return expectDecisionMatches(Matchers.isNotApplicable());
        }

        /**
         * Expects the next decision to be SUSPEND.
         *
         * @return this decision result for chaining
         */
        public DecisionResult expectSuspend() {
            return expectDecisionMatches(Matchers.isSuspend());
        }

        /**
         * Emits a value to a mocked attribute stream.
         *
         * @param mockId the mock identifier from
         * givenAttribute/givenEnvironmentAttribute
         * @param value the value to emit
         * @return this decision result for chaining
         */
        public DecisionResult thenEmit(@NonNull String mockId, @NonNull Value value) {
            actions.add(new Emit(mockId, value));
            return this;
        }

        /**
         * Waits for the specified duration before continuing.
         *
         * @param duration the time to wait
         * @return this decision result for chaining
         */
        public DecisionResult thenAwait(@NonNull Duration duration) {
            actions.add(new Await(duration));
            return this;
        }

        /**
         * Returns the coverage record accumulated during evaluation.
         * <p>
         * Can be called even if {@link #verify()} throws, to retrieve
         * partial coverage data from evaluations that completed before the failure.
         *
         * @return the coverage record, or null if coverage collection is disabled
         */
        public TestCoverageRecord getCoverageRecord() {
            return coverageAccumulator != null ? coverageAccumulator.getRecord() : null;
        }

        /**
         * Executes verification, releases the underlying subscription, and
         * disposes resources.
         * <p>
         * Coverage data is written to disk after verification completes (unless
         * file writing is disabled via {@code withCoverageFileWriteDisabled()}).
         *
         * @return the result of the test
         */
        public TestResult verify() {
            return verify(DEFAULT_TIMEOUT);
        }

        /**
         * Executes verification with the given total timeout.
         * <p>
         * An expectation that is never satisfied within the timeout (the
         * decision stream stays open but does not emit the expected decision)
         * fails the test loudly by throwing an {@link AssertionError}, just
         * like a mismatched decision. Fluent callers that discard the returned
         * {@link TestResult} therefore still fail on a timeout. Only truly
         * unexpected internal exceptions are reported through a returned
         * {@link TestResult#failure}.
         *
         * @param timeout the total time budget for all queued expectations
         * @return a successful {@link TestResult} if all expectations passed
         * @throws AssertionError if an expectation fails or the expected
         * decision never arrives within the timeout
         */
        public TestResult verify(@NonNull Duration timeout) {
            val coverageRecord = coverageAccumulator != null ? coverageAccumulator.getRecord() : null;
            val deadlineNanos  = System.nanoTime() + timeout.toNanos();
            try (val stream = voteWithCoverageStream) {
                for (val action : actions) {
                    action.execute(this, stream, deadlineNanos);
                }
                writeCoverage();
                return TestResult.success(coverageRecord);
            } catch (TestFailureError e) {
                writeCoverage();
                throw enhanceWithVoteTrace(e);
            } catch (AssertionError e) {
                writeCoverage();
                throw enhanceWithVoteTrace(e);
            } catch (IllegalStateException | IllegalArgumentException e) {
                // Usage errors (e.g. emit on an unknown mockId) must fail loudly, not be
                // folded into a discarded TestResult that leaves the test silently green.
                writeCoverage();
                throw enhanceWithVoteTrace(new TestFailureError(e.getMessage(), ExecutionError.of(e), e));
            } catch (Exception e) {
                writeCoverage();
                return TestResult.failure(e, coverageRecord);
            } finally {
                dispose();
            }
        }

        private void receiveDecision(VoteWithCoverage voteWithCoverage) {
            decisionsReceived++;
            lastTracedVote.set(TracedVote.of(voteWithCoverage.vote(), Instant.now()));
            if (coverageAccumulator != null) {
                coverageAccumulator.recordCoverage(voteWithCoverage);
            }
        }

        private void writeCoverage() {
            if (coverageFileWriteEnabled && coverageAccumulator != null && coverageWriter != null
                    && coverageAccumulator.hasCoverage()) {
                coverageWriter.writeSilently(coverageAccumulator.getRecord());
            }
        }

        private void dispose() {
            if (components != null) {
                components.close();
            }
        }

        private AssertionError enhanceWithVoteTrace(AssertionError original) {
            val lastVote = lastVote();
            if (lastVote == null) {
                return original;
            }
            return new AssertionError(withVoteTrace(original.getMessage(), lastVote), original);
        }

        private TestFailureError enhanceWithVoteTrace(TestFailureError original) {
            val lastVote = lastVote();
            if (lastVote == null) {
                return original;
            }
            val failure = switch (original.failure()) {
            case DecisionMismatch mismatch -> mismatch.withLastVote(lastVote);
            case NoDecision none           -> none.withLastVote(lastVote);
            case TestFailure other         -> other;
            };
            return new TestFailureError(withVoteTrace(original.getMessage(), lastVote), failure, original.getCause());
        }

        private @Nullable LastVote lastVote() {
            val tracedVote = lastTracedVote.get();
            if (tracedVote == null) {
                return null;
            }
            val report = VoteReport.from(tracedVote, "test", AuthorizationSubscription.of("", "", ""));
            return new LastVote(ReportTextRenderUtil.textReport(report), tracedVote.vote().toTrace());
        }

        private static String withVoteTrace(String message, LastVote lastVote) {
            return message + "\n\n" + lastVote.report() + "\n=== Full Vote Trace (JSON) ===\n"
                    + ValueJsonMarshaller.toPrettyString(lastVote.trace());
        }

        private static String reasons(List<PartMismatch> mismatches) {
            return mismatches.stream().map(mismatch -> {
                val part = mismatch.part().name().toLowerCase(Locale.ROOT);
                return mismatch.field() == null ? ERROR_PART_NOT_MATCHING.formatted(part, mismatch.expected())
                        : ERROR_FIELD_NOT_MATCHING.formatted(mismatch.field(), part, mismatch.expected());
            }).collect(joining(" "));
        }

        private sealed interface Action {
            void execute(DecisionResult ctx, Stream<VoteWithCoverage> stream, long deadlineNanos)
                    throws InterruptedException;
        }

        private record ExpectDecision(
                String expected,
                @Nullable SourceLocation location,
                Predicate<AuthorizationDecision> matcher,
                Function<AuthorizationDecision, List<PartMismatch>> mismatches,
                Function<AuthorizationDecision, String> describeMismatch) implements Action {
            @Override
            public void execute(DecisionResult ctx, Stream<VoteWithCoverage> stream, long deadlineNanos)
                    throws InterruptedException {
                val decisionNumber = ctx.decisionsReceived + 1;
                val remaining      = deadlineNanos - System.nanoTime();
                if (remaining <= 0L) {
                    throw noDecision(ERROR_TIMEOUT_BEFORE_DECISION, decisionNumber, Reason.TIMEOUT, null);
                }
                final VoteWithCoverage emission;
                try {
                    emission = stream.awaitNext(Duration.ofNanos(remaining));
                } catch (TimeoutException e) {
                    throw noDecision(ERROR_TIMEOUT_AWAITING_DECISION, decisionNumber, Reason.TIMEOUT, e);
                }
                if (emission == null) {
                    throw noDecision(ERROR_STREAM_COMPLETED_BEFORE_DECISION, decisionNumber, Reason.STREAM_COMPLETED,
                            null);
                }
                ctx.receiveDecision(emission);
                val decision = emission.vote().authorizationDecision();
                if (!matcher.test(decision)) {
                    val failure = new DecisionMismatch(decisionNumber, expected, location, decision,
                            mismatches.apply(decision), null);
                    throw new TestFailureError(describeMismatch.apply(decision), failure, null);
                }
            }

            private TestFailureError noDecision(String message, int decisionNumber, Reason reason,
                    @Nullable Throwable cause) {
                return new TestFailureError(message, new NoDecision(decisionNumber, expected, location, reason, null),
                        cause);
            }
        }

        private record Emit(String mockId, Value value) implements Action {
            @Override
            public void execute(DecisionResult ctx, Stream<VoteWithCoverage> stream, long deadlineNanos) {
                ctx.attributeBroker.emit(mockId, value);
            }
        }

        private record Await(Duration duration) implements Action {
            @Override
            public void execute(DecisionResult ctx, Stream<VoteWithCoverage> stream, long deadlineNanos)
                    throws InterruptedException {
                Thread.sleep(duration.toMillis(), duration.toNanosPart() % 1_000_000);
            }
        }
    }
}
