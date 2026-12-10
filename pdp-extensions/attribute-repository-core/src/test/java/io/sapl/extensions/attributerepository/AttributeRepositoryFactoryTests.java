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
package io.sapl.extensions.attributerepository;

import static com.github.valfirst.slf4jtest.LoggingEvent.warn;
import static com.github.valfirst.slf4jtest.TestLoggerFactory.getTestLogger;
import static io.sapl.extensions.attributerepository.AttributeRepositoryFactory.ERROR_ALLOW_AND_DENY;
import static io.sapl.extensions.attributerepository.AttributeRepositoryFactory.ERROR_BUILD_FAILED;
import static io.sapl.extensions.attributerepository.AttributeRepositoryFactory.ERROR_DEFAULT_NOT_ENABLED;
import static io.sapl.extensions.attributerepository.AttributeRepositoryFactory.ERROR_DEFAULT_PLACEHOLDER_UNRESOLVED;
import static io.sapl.extensions.attributerepository.AttributeRepositoryFactory.ERROR_INVALID_INSTANCE;
import static io.sapl.extensions.attributerepository.AttributeRepositoryFactory.ERROR_INVALID_NAME;
import static io.sapl.extensions.attributerepository.AttributeRepositoryFactory.ERROR_INVALID_PDP_ID;
import static io.sapl.extensions.attributerepository.AttributeRepositoryFactory.ERROR_INVALID_VALUE;
import static io.sapl.extensions.attributerepository.AttributeRepositoryFactory.ERROR_MAX_VALUE_BYTES_OUT_OF_RANGE;
import static io.sapl.extensions.attributerepository.AttributeRepositoryFactory.ERROR_PLACEHOLDER_UNRESOLVED;
import static io.sapl.extensions.attributerepository.AttributeRepositoryFactory.ERROR_SETTING_NOT_READ;
import static io.sapl.extensions.attributerepository.AttributeRepositoryFactory.ERROR_SSL_BUNDLE_WITH_INSECURE_TRANSPORT;
import static io.sapl.extensions.attributerepository.AttributeRepositoryFactory.ERROR_TYPE_MISSING;
import static io.sapl.extensions.attributerepository.AttributeRepositoryFactory.ERROR_TYPE_OF_VOLATILE;
import static io.sapl.extensions.attributerepository.AttributeRepositoryFactory.ERROR_TYPE_VOLATILE;
import static io.sapl.extensions.attributerepository.AttributeRepositoryFactory.ERROR_UNKNOWN_FIELD;
import static io.sapl.extensions.attributerepository.AttributeRepositoryFactory.ERROR_UNKNOWN_SETTING;
import static io.sapl.extensions.attributerepository.AttributeRepositoryFactory.ERROR_UNKNOWN_SSL_BUNDLE;
import static io.sapl.extensions.attributerepository.AttributeRepositoryFactory.ERROR_UNKNOWN_TYPE;
import static io.sapl.extensions.attributerepository.AttributeRepositoryFactory.MOST_VOLATILE_VALUE_BYTES;
import static io.sapl.extensions.attributerepository.AttributeRepositoryFactory.WARN_INSECURE_TRANSPORT;
import static io.sapl.extensions.attributerepository.AttributeRepositoryFactory.availableTypes;
import static io.sapl.attributes.repository.AttributeRepositoryRegistry.VOLATILE;
import static io.sapl.extensions.attributerepository.TestAttributeRepositoryProvider.MOST_VALUE_BYTES;
import static io.sapl.pdp.configuration.source.PdpIdValidator.MAX_PDP_ID_LENGTH;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.springframework.core.env.StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.boot.ssl.DefaultSslBundleRegistry;
import org.springframework.boot.ssl.SslBundle;
import org.springframework.boot.ssl.SslBundleKey;
import org.springframework.boot.ssl.SslOptions;
import org.springframework.boot.ssl.SslStoreBundle;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;

import io.sapl.api.model.Value;
import io.sapl.attributes.repository.AttributeAddress;
import io.sapl.attributes.repository.AttributeRepository;
import io.sapl.attributes.repository.AttributeRepositoryRegistry;
import io.sapl.attributes.repository.AttributeRepositoryRegistry.Lookup.None;
import io.sapl.attributes.repository.AttributeRepositoryRegistry.Lookup.Registered;
import io.sapl.attributes.repository.InMemoryAttributeRepository;
import io.sapl.attributes.repository.PublishResult;
import io.sapl.attributes.repository.PublishResult.ValueTooLarge;
import lombok.val;

@DisplayName("AttributeRepositoryFactory")
class AttributeRepositoryFactoryTests {

    private static final String PREFIX      = "io.sapl.pdp.embedded.attribute-repositories";
    private static final String SETTINGS    = "io.sapl.pdp.embedded.attributeRepositories";
    private static final String SPLIT       = "io.sapl.pdp.embedded.attribute.repositories";
    private static final String VARIABLE    = "IO_SAPL_PDP_EMBEDDED_ATTRIBUTEREPOSITORIES_";
    private static final String BUNDLE      = "attribute-db";
    private static final String UNSUPPORTED = "unsupported";
    private static final String PASSWORD    = "s3cret-of-the-database";
    private static final String PLACEHOLDER = "database.host";

    private static final SslBundle TRUSTED      = SslBundle.systemDefault();
    private static final long      WAIT_SECONDS = 20;

    private static final String PDP_ID = "alpha";

    private final List<AttributeRepositoryRegistry> built = new ArrayList<>();

    @AfterEach
    @BeforeEach
    void closeRegistriesAndClearLogAndStores() {
        built.forEach(AttributeRepositoryRegistry::close);
        getTestLogger(AttributeRepositoryFactory.class).clear();
        TestAttributeRepositoryProvider.STORES.clear();
    }

    @Nested
    @DisplayName("builds")
    class Builds {

        @Test
        @DisplayName("only the built-in instance volatile in memory, which is the default, without settings")
        void whenNoSettingsThenOnlyVolatileAsDefault() {
            val registry = build(Map.of());

            assertThat(registry.defaultRepositoryName()).isEqualTo(VOLATILE);
            assertThat(registered(registry, VOLATILE)).returns(null, Registered::allow).returns(null, Registered::deny)
                    .extracting(Registered::repository).isInstanceOf(InMemoryAttributeRepository.class);
            assertThat(registry.repositoryFor(PDP_ID, "test")).isInstanceOf(None.class);
            assertThat(resultOfValueOver(registry, AttributeRepository.DEFAULT_MAX_VALUE_BYTES))
                    .isEqualTo(new ValueTooLarge(AttributeRepository.DEFAULT_MAX_VALUE_BYTES));
        }

        @Test
        @DisplayName("an instance per entry, also two of one type, each on a database of its own, named by type or by field, and the default the settings name")
        void whenTwoInstancesOfOneTypeThenEachBuiltOnItsOwnDatabase() {
            val registry = build(Map.of("instances.test.host", "db-a.invalid", "instances.kundeb.type", "test",
                    "instances.kundeb.host", "db-b.invalid", "default", "test"));

            assertThat(registry.defaultRepositoryName()).isEqualTo("test");
            assertThat(List.of("kundeb", "test")).allSatisfy(name -> assertThat(registered(registry, name).repository())
                    .isInstanceOf(PersistentAttributeRepository.class));
            assertThat(registered(registry, VOLATILE).repository()).isInstanceOf(InMemoryAttributeRepository.class);
            assertThat(TestAttributeRepositoryProvider.STORES).hasSize(2).doesNotHaveDuplicates();
        }

        @Test
        @DisplayName("no disabled instance, and closes the access to its database")
        void whenInstanceDisabledThenNotBuiltAndStoreClosed() {
            val registry = build(Map.of("instances.test.host", "db.invalid", "instances.test.enabled", "false"));

            assertThat(registry.repositoryFor(PDP_ID, "test")).isInstanceOf(None.class);
            assertThat(TestAttributeRepositoryProvider.STORES).singleElement()
                    .satisfies(store -> assertThat(store.closed).isTrue());
        }

        @Test
        @DisplayName("no instance volatile when it is disabled")
        void whenVolatileDisabledThenNoInstanceVolatile() {
            val registry = build(Map.of("instances.volatile.enabled", "false", "instances.test.host", "db.invalid",
                    "default", "test"));

            assertThat(registry.repositoryFor(PDP_ID, VOLATILE)).isInstanceOf(None.class);
            assertThat(registered(registry, "test").repository()).isInstanceOf(PersistentAttributeRepository.class);
        }

        @Test
        @DisplayName("the largest value and the allowed PDP ids of an instance as its fields name them")
        void whenLargestValueAndPdpIdsGivenThenApplied() {
            val registry = build(Map.of("instances.volatile.maxValueBytes", "64", "instances.volatile.pdpIds.allow[0]",
                    PDP_ID, "instances.volatile.pdpIds.allow[1]", "beta"));

            assertThat(resultOfValueOver(registry, 64)).isEqualTo(new ValueTooLarge(64));
            assertThat(registered(registry, VOLATILE)).returns(Set.of(PDP_ID, "beta"), Registered::allow).returns(null,
                    Registered::deny);
            assertThat(registry.repositoryFor("gamma", VOLATILE)).isInstanceOf(None.class);
        }

        @Test
        @DisplayName("the denied PDP ids of an instance as its fields name them")
        void whenDeniedPdpIdsGivenThenApplied() {
            val registry = build(Map.of("instances.volatile.pdpIds.deny[0]", "beta"));

            assertThat(registered(registry, VOLATILE)).returns(null, Registered::allow).returns(Set.of("beta"),
                    Registered::deny);
            assertThat(registry.repositoryFor("beta", VOLATILE)).isInstanceOf(None.class);
        }

        @Test
        @DisplayName("an instance that connects with TLS, trusting the JVM without an SSL bundle and the bundle it names")
        void whenTlsThenTrustFromJvmOrNamedBundle() {
            build(Map.of("instances.test.host", "db.invalid"));
            val withoutBundle = TestAttributeRepositoryProvider.LAST_TRANSPORT.get();
            build(Map.of("instances.test.host", "db.invalid", "instances.test.sslBundle", BUNDLE));
            val withBundle = TestAttributeRepositoryProvider.LAST_TRANSPORT.get();

            assertThat(withoutBundle.isPlainText()).isFalse();
            assertThat(withBundle.sslBundle()).isSameAs(TRUSTED);
            assertThat(getTestLogger(AttributeRepositoryFactory.class).getLoggingEvents()).isEmpty();
        }

        @Test
        @DisplayName("an instance in clear text only if it allows insecure transport, and warns naming the instance")
        void whenInsecureTransportAllowedThenPlainTextAndWarned() {
            build(Map.of("instances.test.host", "db.invalid", "instances.test.allowInsecureTransport", "true"));

            assertThat(TestAttributeRepositoryProvider.LAST_TRANSPORT.get().isPlainText()).isTrue();
            assertThat(getTestLogger(AttributeRepositoryFactory.class).getLoggingEvents())
                    .containsExactly(warn(WARN_INSECURE_TRANSPORT, "test"));
        }

        @Test
        @DisplayName("instances from settings in kebab-case, the canonical form of Spring, like from settings in camelCase")
        void whenSettingsInKebabCaseThenBuilt() {
            val environment = environment(Map.of(), Map.of());
            environment.getPropertySources()
                    .addFirst(new MapPropertySource("kebab",
                            Map.of(PREFIX + ".default", "test", PREFIX + ".instances.test.host", "db.invalid",
                                    PREFIX + ".instances.test.allow-insecure-transport", "true",
                                    PREFIX + ".instances.volatile.max-value-bytes", "64",
                                    PREFIX + ".instances.volatile.pdp-ids.allow[0]", PDP_ID)));
            val registry = AttributeRepositoryFactory.registry(environment, PREFIX, bundles(), 1);
            built.add(registry);

            assertThat(registry.defaultRepositoryName()).isEqualTo("test");
            assertThat(resultOfValueOver(registry, 64)).isEqualTo(new ValueTooLarge(64));
            assertThat(registered(registry, VOLATILE)).returns(Set.of(PDP_ID), Registered::allow);
            assertThat(TestAttributeRepositoryProvider.LAST_TRANSPORT.get().isPlainText()).isTrue();
        }

        @Test
        @DisplayName("an instance from environment variables that name the prefix and the fields without their dashes")
        void whenEnvironmentVariablesWithoutDashesThenBuilt() {
            val registry = build(Map.of(),
                    Map.of(VARIABLE + "INSTANCES_TEST_HOST", "db.invalid", VARIABLE + "INSTANCES_TEST_MAXVALUEBYTES",
                            "64", VARIABLE + "INSTANCES_TEST_ALLOWINSECURETRANSPORT", "true",
                            VARIABLE + "INSTANCES_TEST_PDPIDS_ALLOW", "alpha,beta"));

            assertThat(registered(registry, "test")).returns(Set.of(PDP_ID, "beta"), Registered::allow);
            assertThat(TestAttributeRepositoryProvider.LAST_TRANSPORT.get().isPlainText()).isTrue();
        }

        @Test
        @DisplayName("the instances below a prefix without a dash, which has only one spelling")
        void whenPrefixWithoutDashThenBuilt() {
            val environment = environment(Map.of(), Map.of("SAPL_REPOSITORIES_INSTANCES_VOLATILE_MAXVALUEBYTES", "64"));
            val registry    = AttributeRepositoryFactory.registry(environment, "sapl.repositories", bundles(), 1);
            built.add(registry);

            assertThat(resultOfValueOver(registry, 64)).isEqualTo(new ValueTooLarge(64));
        }

        @Test
        @DisplayName("only the instance volatile when the instances are left empty")
        void whenInstancesLeftEmptyThenOnlyVolatile() {
            val registry = build(Map.of("instances", ""));

            assertThat(registered(registry, VOLATILE).repository()).isInstanceOf(InMemoryAttributeRepository.class);
        }

        @Test
        @DisplayName("an instance that no PDP id may use when its allow is empty")
        void whenAllowEmptyThenNoPdpIdMayUseTheInstance() {
            val registry = build(Map.of("instances.volatile.pdpIds.allow", ""));

            assertThat(registry.repositoryFor(PDP_ID, VOLATILE)).isInstanceOf(None.class);
        }

        @Test
        @DisplayName("an instance whose fields come from placeholders")
        void whenFieldFromPlaceholderThenResolved() {
            val registry = build(Map.of("instances.test.host", "${" + PLACEHOLDER + "}", PLACEHOLDER, "db.invalid",
                    "default", "test"));

            assertThat(registered(registry, "test").repository()).isInstanceOf(PersistentAttributeRepository.class);
        }
    }

    @Nested
    @DisplayName("refuses to start")
    class Refuses {

        @MethodSource("invalidSettings")
        @ParameterizedTest(name = "{0}")
        @DisplayName("on invalid settings with a message that names the instance and the field but no value, and leaves nothing open")
        void whenSettingsInvalidThenRefusedWithMessageAndNothingOpen(String description, Map<String, Object> settings,
                String message) {
            val all = new HashMap<String, Object>(settings);
            all.put("instances.aaa.type", "test");
            all.put("instances.aaa.host", "db.invalid");
            all.put("instances.aaa.password", PASSWORD);

            assertThatExceptionOfType(InvalidSettingsException.class).isThrownBy(() -> build(all)).withMessage(message)
                    .withMessageNotContaining(PASSWORD);
            assertThat(TestAttributeRepositoryProvider.STORES).allSatisfy(store -> assertThat(store.closed).isTrue());
        }

        static Stream<Arguments> invalidSettings() {
            return Stream.of(
                    arguments("a name with an upper case letter", Map.of("instances.kundeA.type", "test"),
                            ERROR_INVALID_NAME.formatted("kundeA")),
                    arguments("a name with a dash", Map.of("instances.kunde-a.type", "test"),
                            ERROR_INVALID_NAME.formatted("kunde-a")),
                    arguments("a name that starts with a digit", Map.of("instances.1kunde.type", "test"),
                            ERROR_INVALID_NAME.formatted("1kunde")),
                    arguments("an unknown field of a database",
                            Map.of("instances.test.host", "db.invalid", "instances.test.hots", "db.invalid"),
                            ERROR_UNKNOWN_FIELD.formatted("test", "hots")),
                    arguments("a field of a database at volatile", Map.of("instances.volatile.host", "db.invalid"),
                            ERROR_UNKNOWN_FIELD.formatted(VOLATILE, "host")),
                    arguments("an SSL bundle at volatile", Map.of("instances.volatile.sslBundle", BUNDLE),
                            ERROR_UNKNOWN_FIELD.formatted(VOLATILE, "sslBundle")),
                    arguments("an unknown setting beside the instances", Map.of("capacity", "10"),
                            ERROR_UNKNOWN_SETTING.formatted("capacity")),
                    arguments("an unknown setting of two words beside the instances", Map.of("maxCapacity", "10"),
                            ERROR_UNKNOWN_SETTING.formatted("maxCapacity")),
                    arguments("a largest value that is no number",
                            Map.of("instances.test.host", "db.invalid", "instances.test.maxValueBytes", "many"),
                            ERROR_INVALID_VALUE.formatted("maxValueBytes", "test")),
                    arguments("enabled that is no boolean", Map.of("instances.volatile.enabled", "maybe"),
                            ERROR_INVALID_VALUE.formatted("enabled", VOLATILE)),
                    arguments("no type at a name that is no type", Map.of("instances.kundea.host", "db.invalid"),
                            ERROR_TYPE_MISSING.formatted("kundea", availableTypes())),
                    arguments("an unknown type",
                            Map.of("instances.kundea.type", "oracle", "instances.kundea.host", "db.invalid"),
                            ERROR_UNKNOWN_TYPE.formatted("kundea", "oracle", availableTypes())),
                    arguments("the type of a database in upper case",
                            Map.of("instances.kundea.type", "TEST", "instances.kundea.host", "db.invalid"),
                            ERROR_UNKNOWN_TYPE.formatted("kundea", "TEST", availableTypes())),
                    arguments("the type volatile at another instance", Map.of("instances.kundea.type", VOLATILE),
                            ERROR_TYPE_VOLATILE.formatted("kundea")),
                    arguments("a type at volatile", Map.of("instances.volatile.type", "test"), ERROR_TYPE_OF_VOLATILE),
                    arguments("allow and deny together",
                            Map.of("instances.volatile.pdpIds.allow", "alpha", "instances.volatile.pdpIds.deny",
                                    "beta"),
                            ERROR_ALLOW_AND_DENY.formatted(VOLATILE)),
                    arguments("a largest value of zero at volatile", Map.of("instances.volatile.maxValueBytes", "0"),
                            ERROR_MAX_VALUE_BYTES_OUT_OF_RANGE.formatted(VOLATILE, MOST_VOLATILE_VALUE_BYTES)),
                    arguments("a largest value beyond memory",
                            Map.of("instances.volatile.maxValueBytes", String.valueOf(MOST_VOLATILE_VALUE_BYTES + 1)),
                            ERROR_MAX_VALUE_BYTES_OUT_OF_RANGE.formatted(VOLATILE, MOST_VOLATILE_VALUE_BYTES)),
                    arguments("a largest value beyond the database",
                            Map.of("instances.test.host", "db.invalid", "instances.test.maxValueBytes",
                                    String.valueOf(MOST_VALUE_BYTES + 1)),
                            ERROR_MAX_VALUE_BYTES_OUT_OF_RANGE.formatted("test", MOST_VALUE_BYTES)),
                    arguments("a default that is no instance", Map.of("default", "kundea"),
                            ERROR_DEFAULT_NOT_ENABLED.formatted("kundea")),
                    arguments("a default that is disabled",
                            Map.of("default", VOLATILE, "instances.volatile.enabled", "false"),
                            ERROR_DEFAULT_NOT_ENABLED.formatted(VOLATILE)),
                    arguments("an unknown SSL bundle",
                            Map.of("instances.test.host", "db.invalid", "instances.test.sslBundle", "unknown"),
                            ERROR_UNKNOWN_SSL_BUNDLE.formatted("test", "unknown")),
                    arguments("an SSL bundle with insecure transport",
                            Map.of("instances.test.host", "db.invalid", "instances.test.sslBundle", BUNDLE,
                                    "instances.test.allowInsecureTransport", "true"),
                            ERROR_SSL_BUNDLE_WITH_INSECURE_TRANSPORT.formatted("test")),
                    arguments("an SSL bundle whose options name a protocol the JVM does not support",
                            Map.of("instances.test.host", "db.invalid", "instances.test.sslBundle", UNSUPPORTED),
                            ERROR_INVALID_INSTANCE.formatted("test", OptionsSslContext.ERROR_UNSUPPORTED_OPTIONS)),
                    arguments("a missing field of the database", Map.of("instances.test.sslBundle", BUNDLE),
                            ERROR_INVALID_INSTANCE.formatted("test",
                                    ProviderFields.ERROR_MISSING_FIELD.formatted("host"))),
                    arguments("a blank required field of the database", Map.of("instances.test.host", " "),
                            ERROR_INVALID_INSTANCE.formatted("test",
                                    ProviderFields.ERROR_BLANK_FIELD.formatted("host"))),
                    arguments("a field with a placeholder that cannot be resolved",
                            Map.of("instances.test.host", "${missing.host}"),
                            ERROR_PLACEHOLDER_UNRESOLVED.formatted("host", "test")),
                    arguments("a field of two words with a placeholder that cannot be resolved",
                            Map.of("instances.test.host", "db.invalid", "instances.test.sslBundle",
                                    "${missing.bundle}"),
                            ERROR_PLACEHOLDER_UNRESOLVED.formatted("sslBundle", "test")),
                    arguments("a credential with a placeholder that cannot be resolved",
                            Map.of("instances.test.host", "db.invalid", "instances.test.password",
                                    PASSWORD + "${missing.password}"),
                            ERROR_PLACEHOLDER_UNRESOLVED.formatted("password", "test")),
                    arguments("a default with a placeholder that cannot be resolved",
                            Map.of("default", "${missing.default}"), ERROR_DEFAULT_PLACEHOLDER_UNRESOLVED),
                    arguments("an allowed PDP id that no PDP id can be",
                            Map.of("instances.volatile.pdpIds.allow", "kunde a"),
                            ERROR_INVALID_PDP_ID.formatted(VOLATILE, MAX_PDP_ID_LENGTH)),
                    arguments("a denied PDP id that no PDP id can be",
                            Map.of("instances.volatile.pdpIds.deny[0]", "alpha", "instances.volatile.pdpIds.deny[1]",
                                    "b/c"),
                            ERROR_INVALID_PDP_ID.formatted(VOLATILE, MAX_PDP_ID_LENGTH)),
                    arguments("instances that are a value instead of instances", Map.of("instances", "test"),
                            ERROR_UNKNOWN_SETTING.formatted("instances")),
                    arguments("a driver that fails with a credential in its message",
                            Map.of("instances.test.host", TestAttributeRepositoryProvider.FAILING_HOST),
                            ERROR_BUILD_FAILED.formatted("test", IllegalStateException.class.getName())));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("settingsBelowTheSplitPrefix")
        @DisplayName("on a setting below the prefix with a dot for its dash, which nothing reads, with a message that names the spelling that is read")
        void whenSettingBelowSplitPrefixThenRefusedNamingTheSpelling(String description, Map<String, Object> properties,
                Map<String, Object> environmentVariables, String setting) {
            val environment = environment(Map.of(), environmentVariables);
            environment.getPropertySources().addLast(new MapPropertySource("split", properties));
            val bundles = bundles();

            assertThatExceptionOfType(InvalidSettingsException.class)
                    .isThrownBy(() -> AttributeRepositoryFactory.registry(environment, PREFIX, bundles, 1))
                    .withMessage(ERROR_SETTING_NOT_READ.formatted(setting, SETTINGS, VARIABLE))
                    .withMessageNotContaining(PASSWORD);
        }

        static Stream<Arguments> settingsBelowTheSplitPrefix() {
            return Stream.of(
                    arguments("from an environment variable with an underscore for the dash", Map.of(),
                            Map.of("IO_SAPL_PDP_EMBEDDED_ATTRIBUTE_REPOSITORIES_INSTANCES_TEST_PASSWORD", PASSWORD),
                            SPLIT + ".instances.test.password"),
                    arguments("from a property", Map.of(SPLIT + ".default", PASSWORD), Map.of(), SPLIT + ".default"));
        }

        @Test
        @DisplayName("on a capacity of less than one")
        void whenCapacityNotPositiveThenRefused() {
            val environment = environment(Map.of(), Map.of());
            val bundles     = bundles();
            assertThatIllegalArgumentException()
                    .isThrownBy(() -> AttributeRepositoryFactory.registry(environment, PREFIX, bundles, 0))
                    .withMessage(AttributeRepositoryFactory.ERROR_CAPACITY_NOT_POSITIVE.formatted(0));
        }
    }

    /**
     * The result of a put into the instance volatile whose value has one byte
     * more than given. The text of a text value is its tag, two quotes and the
     * text.
     */
    private static PublishResult resultOfValueOver(AttributeRepositoryRegistry registry, int maxValueBytes) {
        val repository = registered(registry, VOLATILE).repository();
        val result     = new CompletableFuture<PublishResult>();
        repository.put(PDP_ID, new AttributeAddress(null, "test.a", List.of()), Value.of("x".repeat(maxValueBytes - 2)),
                result::complete);
        return result.orTimeout(WAIT_SECONDS, SECONDS).join();
    }

    /** The instance of a name as the PDP id of the tests gets it. */
    private static Registered registered(AttributeRepositoryRegistry registry, String name) {
        return (Registered) registry.repositoryFor(PDP_ID, name);
    }

    private AttributeRepositoryRegistry build(Map<String, Object> settings) {
        return build(settings, Map.of());
    }

    private AttributeRepositoryRegistry build(Map<String, Object> settings, Map<String, Object> environmentVariables) {
        val registry = AttributeRepositoryFactory.registry(environment(settings, environmentVariables), PREFIX,
                bundles(), 1);
        built.add(registry);
        return registry;
    }

    /**
     * The settings below the prefix in camelCase, a setting outside of it for a placeholder,
     * and the given environment variables as the only ones.
     */
    private static StandardEnvironment environment(Map<String, Object> settings,
            Map<String, Object> environmentVariables) {
        val properties = new HashMap<String, Object>();
        settings.forEach(
                (name, value) -> properties.put(PLACEHOLDER.equals(name) ? name : SETTINGS + "." + name, value));
        val environment = new StandardEnvironment();
        environment.getPropertySources().replace(SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                new SystemEnvironmentPropertySource(SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, environmentVariables));
        environment.getPropertySources().addFirst(new MapPropertySource("test", properties));
        return environment;
    }

    private static DefaultSslBundleRegistry bundles() {
        val bundles = new DefaultSslBundleRegistry();
        bundles.registerBundle(BUNDLE, TRUSTED);
        bundles.registerBundle(UNSUPPORTED,
                SslBundle.of(SslStoreBundle.NONE, SslBundleKey.NONE, SslOptions.of(null, Set.of("TLSv9"))));
        return bundles;
    }
}
