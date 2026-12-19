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
package io.sapl.pdp;

import static io.sapl.api.pdp.StreamingPolicyDecisionPoint.DEFAULT_PDP_ID;

import java.io.InputStream;
import java.net.http.HttpClient;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

import org.jspecify.annotations.Nullable;

import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.OctetKeyPair;

import io.sapl.api.functions.FunctionBroker;
import io.sapl.api.model.Value;
import io.sapl.api.pdp.DecisionInterceptor;
import io.sapl.api.pdp.SubscriptionLifecycleListener;
import io.sapl.api.pdp.configuration.CombiningAlgorithm;
import io.sapl.api.pdp.configuration.PDPConfiguration;
import io.sapl.api.pdp.configuration.PdpData;
import io.sapl.api.stream.RealTimeScheduler;
import io.sapl.api.stream.TimeScheduler;
import io.sapl.attributes.broker.AttributeBroker;
import io.sapl.attributes.broker.pip.PipLoadException;
import io.sapl.attributes.broker.pip.PolicyInformationPointAttributeBroker;
import io.sapl.attributes.http.BlockingWebClient;
import io.sapl.attributes.libraries.HttpPolicyInformationPoint;
import io.sapl.attributes.libraries.JWTKeyProvider;
import io.sapl.attributes.libraries.JWTPolicyInformationPoint;
import io.sapl.attributes.libraries.TimePolicyInformationPoint;
import io.sapl.attributes.libraries.X509PolicyInformationPoint;
import io.sapl.attributes.repository.AttributeRepositoryRegistry;
import io.sapl.functions.DefaultFunctionBroker;
import io.sapl.functions.DefaultLibraries;
import io.sapl.pdp.configuration.ConfigurationIds;
import io.sapl.pdp.configuration.EmptyExtensionsProcessor;
import io.sapl.pdp.configuration.ExtensionsProcessor;
import io.sapl.pdp.configuration.PDPConfigurationException;
import io.sapl.pdp.configuration.PdpState;
import io.sapl.pdp.configuration.PdpVoterSource;
import io.sapl.pdp.configuration.bundle.BundleParser;
import io.sapl.pdp.configuration.bundle.BundleSecurityPolicy;
import io.sapl.pdp.configuration.realm.InMemoryRealmSequenceStore;
import io.sapl.pdp.configuration.realm.RealmSequenceStore;
import io.sapl.pdp.configuration.source.*;
import io.sapl.pdp.plugins.PluginsBundle;
import io.sapl.pdp.plugins.PluginsSource;
import io.sapl.pdp.plugins.StaticPluginsSource;
import io.sapl.secrets.Keyring;

import lombok.extern.slf4j.Slf4j;
import lombok.val;

import tools.jackson.databind.json.JsonMapper;

/**
 * Fluent builder for creating a Policy Decision Point with configurable
 * function libraries, policy information points,
 * and configuration sources.
 * <h2>Basic Usage</h2>
 *
 * <pre>{@code
 * var pdpComponents = PolicyDecisionPointBuilder.withDefaults().withFunctionLibrary(new MyCustomLibrary())
 *         .withPolicyInformationPoint(new MyCustomPIP()).build();
 *
 * var pdp = pdpComponents.pdp();
 * pdpComponents.pdpVoterSource().loadConfiguration(pdpConfiguration);
 * }</pre>
 *
 * <h2>Configuration Sources</h2>
 *
 * <pre>{@code
 * // From filesystem directory
 * var pdpComponents = PolicyDecisionPointBuilder.withDefaults().withDirectorySource(Path.of("/policies")).build();
 *
 * // From bundle files
 * var securityPolicy = BundleSecurityPolicy.builder(publicKey).build();
 * var pdpComponents = PolicyDecisionPointBuilder.withDefaults()
 *         .withBundleDirectorySource(Path.of("/bundles"), securityPolicy).build();
 *
 * // From classpath resources
 * var pdpComponents = PolicyDecisionPointBuilder.withDefaults().withResourcesSource("/policies").build();
 * }</pre>
 *
 * <h2>Lifecycle</h2>
 * <p>
 * The returned {@link PDPComponents} is an {@link AutoCloseable}. Call
 * {@link PDPComponents#close()} (or use a try-with-resources block) on
 * shutdown to release every component held by the builder.
 * </p>
 *
 * @see PDPComponents
 */
@Slf4j
public class PolicyDecisionPointBuilder {

    private final JsonMapper mapper;
    private Clock            clock;

    // Observability timestamp source (decision trace, attribute freshness),
    // distinct from the temporal
    // clock. Null defaults to the temporal clock. ownsTimestampSource gates
    // closing.
    private InstantSource timestampSource;
    private boolean       ownsTimestampSource = false;

    private boolean includeDefaultFunctionLibraries       = true;
    private boolean includeDefaultPolicyInformationPoints = true;

    private final List<Object> functionLibraries       = new ArrayList<>();
    private final List<Object> policyInformationPoints = new ArrayList<>();

    private IdFactory idFactory;

    private int                         functionCacheSize = -1;
    private FunctionBroker              externalFunctionBroker;
    private PluginsSource               externalPluginsSource;
    private AttributeBroker             externalAttributeBroker;
    private AttributeRepositoryRegistry externalAttributeRepositoryRegistry;
    private boolean                     noRepositories;

    private final List<DecisionInterceptor>           decisionInterceptors = new ArrayList<>();
    private final List<SubscriptionLifecycleListener> lifecycleListeners   = new ArrayList<>();
    private ExtensionsProcessor                       extensionsProcessor  = new EmptyExtensionsProcessor();

    private PDPConfigurationSource              configurationSource;
    private final Map<String, PDPConfiguration> initialConfigurations = new LinkedHashMap<>();
    private RealmSequenceStore                  realmSequenceStore    = new InMemoryRealmSequenceStore();

    private CombiningAlgorithm combiningAlgorithm;
    private final List<String> policyDocuments = new ArrayList<>();

    private Keyring secretsDecryptionKeyring;
    private boolean acceptUnencryptedSecrets;

    static final String ERROR_ATTRIBUTE_BROKER_WITHOUT_REPOSITORIES = "An attribute broker was given without its attribute repository registry. Give the registry the broker reads from with withAttributeRepositoryRegistry, or state with withNoRepositories that it reads from none.";
    static final String ERROR_DECRYPTION_KEYRING_MUST_NOT_BE_EMPTY  = "Secrets decryption keyring must not be empty.";
    static final String ERROR_DECRYPTION_KEY_MUST_BE_PRIVATE        = "Secrets decryption key must contain a private key component.";
    static final String ERROR_DECRYPTION_KEY_MUST_BE_X25519         = "Secrets decryption key must be an X25519 key.";
    static final String ERROR_DECRYPTION_KEY_MUST_NOT_BE_NULL       = "Secrets decryption key must not be null.";
    static final String ERROR_EXTENSIONS_PROCESSOR_NULL             = "The extensionsProcessor must not be null.";
    static final String ERROR_INITIAL_CONFIGURATION_ALREADY_SET     = "An initial configuration for pdpId '%s' has already been registered.";
    static final String ERROR_INITIAL_CONFIGURATION_FAILED          = "The initial configuration for pdpId '%s' failed to compile: %s";
    static final String ERROR_NO_PLUGINS_AVAILABLE                  = "Cannot build the PDP: no plugins bundle is available from the plugins source.";
    static final String ERROR_REALM_SEQUENCE_STORE_NULL             = "The realmSequenceStore must not be null.";
    static final String ERROR_REGISTRY_WITH_NO_REPOSITORIES         = "An attribute repository registry was given together with withNoRepositories, but a PDP has either attribute repository instances or none.";
    static final String ERROR_SOURCE_ALREADY_REGISTERED             = "A configuration source has already been registered. Only one source is allowed.";
    static final String WARN_ACCEPTING_UNENCRYPTED_SECRETS          = "SECURITY: Accepting unencrypted secrets. Configurations may carry secrets in cleartext. Use only in trusted or development environments.";
    static final String WARN_ERROR_CLOSING_RESOURCE                 = "Error closing {} during failed PDP build: {}";

    private static final Duration HTTP_CONNECT_TIMEOUT = Duration.ofSeconds(10L);

    private PolicyDecisionPointBuilder(JsonMapper mapper) {
        this.mapper = mapper;
        this.clock  = Clock.systemUTC();
    }

    /**
     * Creates a builder with default function libraries and policy information
     * points enabled, using a new ObjectMapper.
     *
     * @return a new builder instance
     */
    public static PolicyDecisionPointBuilder withDefaults() {
        return new PolicyDecisionPointBuilder(JsonMapper.builder().build());
    }

    /**
     * Creates a builder with default function libraries and policy information
     * points enabled.
     *
     * @param mapper the JsonMapper for JSON processing
     * @return a new builder instance
     */
    public static PolicyDecisionPointBuilder withDefaults(JsonMapper mapper) {
        return new PolicyDecisionPointBuilder(mapper);
    }

    /**
     * Creates a builder without any default libraries or PIPs, using a new
     * ObjectMapper.
     *
     * @return a new builder instance with defaults disabled
     */
    public static PolicyDecisionPointBuilder withoutDefaults() {
        return withoutDefaults(JsonMapper.builder().build());
    }

    /**
     * Creates a builder without any default libraries or PIPs. Use this for minimal
     * configurations or testing.
     *
     * @param mapper the JsonMapper for JSON processing
     * @return a new builder instance with defaults disabled
     */
    public static PolicyDecisionPointBuilder withoutDefaults(JsonMapper mapper) {
        return new PolicyDecisionPointBuilder(mapper).withoutDefaultFunctionLibraries()
                .withoutDefaultPolicyInformationPoints();
    }

    /**
     * Sets the clock that drives time-based policy reasoning: the time PIP,
     * certificate validity, JWT expiry, and scheduling. Defaults to
     * {@link Clock#systemUTC()}. This is independent of the timestamp source for
     * observability stamps (see {@link #withTimestampSource} and
     * {@link #withCoarseTimestamps}).
     *
     * @param clock the temporal-reasoning clock
     * @return this builder
     */
    public PolicyDecisionPointBuilder withClock(Clock clock) {
        this.clock = clock;
        return this;
    }

    /**
     * Disables loading of default function libraries.
     *
     * @return this builder
     */
    public PolicyDecisionPointBuilder withoutDefaultFunctionLibraries() {
        this.includeDefaultFunctionLibraries = false;
        return this;
    }

    /**
     * Disables loading of default policy information points.
     *
     * @return this builder
     */
    public PolicyDecisionPointBuilder withoutDefaultPolicyInformationPoints() {
        this.includeDefaultPolicyInformationPoints = false;
        return this;
    }

    /**
     * Sets the source used for observability timestamps (decision-trace
     * timestamps and attribute value freshness). This is independent of the
     * temporal-reasoning clock, which keeps driving time-based policy logic
     * (JWT expiry, certificate validity, the time PIP, scheduling). The caller
     * retains ownership: the source is not closed when the PDP is closed.
     *
     * @param source the timestamp source
     * @return this builder
     */
    public PolicyDecisionPointBuilder withTimestampSource(InstantSource source) {
        this.timestampSource     = source;
        this.ownsTimestampSource = false;
        return this;
    }

    /**
     * Uses a coarse-resolution cached clock ({@link CoarseClock}) for
     * observability timestamps. The clock is created and owned by the resulting
     * PDP and is closed when the PDP is closed. The cached read is far cheaper
     * than {@link java.time.Clock#instant()} on high-throughput timestamping
     * paths, at the cost of coarser (interval-bounded) timestamp precision.
     * Temporal reasoning is unaffected and stays on the accurate clock.
     *
     * @return this builder
     */
    public PolicyDecisionPointBuilder withCoarseTimestamps() {
        this.timestampSource     = new CoarseClock();
        this.ownsTimestampSource = true;
        return this;
    }

    /**
     * Adds a function library instance.
     *
     * @param libraryInstance the function library instance
     * @return this builder
     */
    public PolicyDecisionPointBuilder withFunctionLibrary(Object libraryInstance) {
        this.functionLibraries.add(libraryInstance);
        return this;
    }

    /**
     * Adds multiple function library instances. Useful for Spring integration
     * where library beans are collected automatically.
     *
     * @param libraryInstances the function library instances
     * @return this builder
     */
    public PolicyDecisionPointBuilder withFunctionLibraries(Collection<?> libraryInstances) {
        this.functionLibraries.addAll(libraryInstances);
        return this;
    }

    /**
     * Adds a policy information point instance.
     *
     * @param pip
     * the policy information point
     *
     * @return this builder
     */
    public PolicyDecisionPointBuilder withPolicyInformationPoint(Object pip) {
        this.policyInformationPoints.add(pip);
        return this;
    }

    /**
     * Adds multiple policy information point instances. This is useful for Spring
     * integration where PIPs are collected
     * automatically.
     *
     * @param pips
     * the policy information points
     *
     * @return this builder
     */
    public PolicyDecisionPointBuilder withPolicyInformationPoints(Collection<?> pips) {
        this.policyInformationPoints.addAll(pips);
        return this;
    }

    /**
     * Sets a pre-built function broker. When set, the builder will use this broker
     * instead of creating a new one. This
     * is useful for Spring integration where the broker is managed as a bean with
     * its own attribute dependencies.
     * <p>
     * When an external broker is provided, the {@code withFunctionLibrary} and
     * {@code withFunctionLibraries} methods have no effect. Configure libraries
     * directly on the provided broker instead.
     *
     * @param functionBroker
     * the pre-configured function broker
     *
     * @return this builder
     */
    public PolicyDecisionPointBuilder withFunctionBroker(FunctionBroker functionBroker) {
        this.externalFunctionBroker = functionBroker;
        return this;
    }

    /**
     * Sets a {@link PluginsSource}. When set the source overrides every
     * other plugin-side configuration on the builder (function libraries,
     * decision interceptors, lifecycle listeners). The voter source
     * subscribes to it for snapshots. Emissions after build time trigger
     * recompile of every retained PDP configuration.
     *
     * @param source the plugins source
     * @return this builder
     */
    public PolicyDecisionPointBuilder withPluginsSource(PluginsSource source) {
        this.externalPluginsSource = source;
        return this;
    }

    /**
     * Sets the maximum number of entries in the function result cache.
     * SAPL functions are pure and side-effect-free, so results are cached
     * across evaluations. Uses Window-TinyLFU eviction via Caffeine.
     * Default is 10,000 entries. A size of zero turns the cache off.
     *
     * @param size maximum cache entries
     * @return this builder
     */
    public PolicyDecisionPointBuilder withFunctionCacheSize(int size) {
        this.functionCacheSize = size;
        return this;
    }

    /**
     * Sets a custom {@link AttributeBroker}. When set, this broker is
     * used as-is and the builder builds none. The attribute repository
     * registry the broker reads from must be given as well, with
     * {@link #withAttributeRepositoryRegistry(AttributeRepositoryRegistry)},
     * since a configuration is checked against it. A broker that reads from
     * none needs {@link #withNoRepositories()}.
     *
     * @param attributeBroker the pre-configured attribute broker
     * @return this builder
     */
    public PolicyDecisionPointBuilder withAttributeBroker(AttributeBroker attributeBroker) {
        this.externalAttributeBroker = attributeBroker;
        return this;
    }

    /**
     * Sets the attribute repository instances for invocations that have no
     * matching PIP. The PIP broker routes catalog-matched invocations through
     * the loaded PIPs and the rest to the instance an invocation names. If
     * not set, the PDP has the one instance
     * {@value AttributeRepositoryRegistry#VOLATILE} in memory. The registry
     * stays with the caller, who closes it.
     * <p>
     * With {@link #withAttributeBroker(AttributeBroker)} it is the registry
     * that broker reads from.
     *
     * @param attributeRepositoryRegistry the attribute repository instances
     * @return this builder
     */
    public PolicyDecisionPointBuilder withAttributeRepositoryRegistry(
            AttributeRepositoryRegistry attributeRepositoryRegistry) {
        this.externalAttributeRepositoryRegistry = attributeRepositoryRegistry;
        return this;
    }

    /**
     * Builds a PDP without attribute repository instances. An invocation that
     * has no matching PIP is undefined, and a configuration that names an
     * attribute repository instance is rejected.
     *
     * @return this builder
     */
    public PolicyDecisionPointBuilder withNoRepositories() {
        this.noRepositories = true;
        return this;
    }

    /**
     * Sets a custom ID factory for generating subscription IDs. If not set, a
     * default factory will be used.
     *
     * @param idFactory
     * the ID factory
     *
     * @return this builder
     */
    public PolicyDecisionPointBuilder withIdFactory(IdFactory idFactory) {
        this.idFactory = idFactory;
        return this;
    }

    /**
     * Adds a decision interceptor that observes every
     * {@link io.sapl.api.pdp.TracedDecision}
     * produced by the PDP.
     *
     * @param interceptor the decision interceptor to add
     * @return this builder
     */
    public PolicyDecisionPointBuilder withDecisionInterceptor(DecisionInterceptor interceptor) {
        this.decisionInterceptors.add(interceptor);
        return this;
    }

    /**
     * Adds a collection of decision interceptors. Useful for Spring
     * integration where interceptor beans are collected automatically.
     *
     * @param interceptors the decision interceptors to add
     * @return this builder
     */
    public PolicyDecisionPointBuilder withDecisionInterceptors(Collection<? extends DecisionInterceptor> interceptors) {
        this.decisionInterceptors.addAll(interceptors);
        return this;
    }

    /**
     * Sets the extension processor through which the PDP coordinates
     * bundle-carried extension data with the host. Defaults to
     * {@link EmptyExtensionsProcessor}, which is a no-op for configurations
     * without required capabilities and rejects any that declare one it cannot
     * deploy. A configuration goes live only when its policies compile and the
     * processor accepts its extension slice. See {@link ExtensionsProcessor}.
     *
     * @param extensionsProcessor the extension processor
     * @return this builder
     */
    public PolicyDecisionPointBuilder withExtensionsProcessor(ExtensionsProcessor extensionsProcessor) {
        this.extensionsProcessor = Objects.requireNonNull(extensionsProcessor, ERROR_EXTENSIONS_PROCESSOR_NULL);
        return this;
    }

    /**
     * Adds a subscription lifecycle listener that receives one
     * {@code onSubscribe} call when an authorization subscription stream
     * begins and one {@code onUnsubscribe} call when it ends.
     *
     * @param listener the lifecycle listener to add
     * @return this builder
     */
    public PolicyDecisionPointBuilder withSubscriptionLifecycleListener(SubscriptionLifecycleListener listener) {
        this.lifecycleListeners.add(listener);
        return this;
    }

    /**
     * Adds a collection of subscription lifecycle listeners. Useful for
     * Spring integration where listener beans are collected
     * automatically.
     *
     * @param listeners the lifecycle listeners to add
     * @return this builder
     */
    public PolicyDecisionPointBuilder withSubscriptionLifecycleListeners(
            Collection<? extends SubscriptionLifecycleListener> listeners) {
        this.lifecycleListeners.addAll(listeners);
        return this;
    }

    /**
     * Sets a custom configuration source factory. The factory receives a consumer
     * and must return a source that will
     * invoke the consumer when configurations are loaded or updated.
     * <p>
     * The source is created during build. The consumer is connected to the
     * configuration register so configurations are
     * automatically loaded into the PDP.
     * <p>
     * Only one configuration source can be registered. Attempting to register
     * multiple sources will throw an exception.
     *
     * @param configurationSource
     * the configuration source to register
     *
     * @return this builder
     *
     * @throws IllegalStateException
     * if a configuration source has already been registered
     */
    public PolicyDecisionPointBuilder withConfigurationSource(PDPConfigurationSource configurationSource) {
        if (this.configurationSource != null) {
            throw new IllegalStateException(ERROR_SOURCE_ALREADY_REGISTERED);
        }
        this.configurationSource = configurationSource;
        return this;
    }

    /**
     * Sets the X25519 recipient private key with which this PDP unseals the secrets
     * of the configurations it consumes.
     * <p>
     * The key is the identity of the recipient (this PDP, or the cluster that shares
     * it). Bundles whose secrets were sealed to the matching public key via
     * {@code BundleBuilder.sealSecretsWith} are decrypted as they are ingested,
     * after the source has verified them. Sources are unaffected. When no key is
     * configured, a configuration with sealed secrets is refused.
     *
     * @param recipientPrivateKey
     * the X25519 recipient private key
     *
     * @return this builder
     *
     * @throws IllegalArgumentException
     * if the key is null, not X25519, or has no private component
     */
    public PolicyDecisionPointBuilder withSecretsDecryptionKey(OctetKeyPair recipientPrivateKey) {
        if (recipientPrivateKey == null) {
            throw new IllegalArgumentException(ERROR_DECRYPTION_KEY_MUST_NOT_BE_NULL);
        }
        if (!Curve.X25519.equals(recipientPrivateKey.getCurve())) {
            throw new IllegalArgumentException(ERROR_DECRYPTION_KEY_MUST_BE_X25519);
        }
        if (!recipientPrivateKey.isPrivate()) {
            throw new IllegalArgumentException(ERROR_DECRYPTION_KEY_MUST_BE_PRIVATE);
        }
        return withSecretsDecryptionKeyring(Keyring.of(recipientPrivateKey));
    }

    /**
     * Sets the X25519 recipient private keys with which this PDP unseals
     * configuration secrets. Each sealed leaf is routed exclusively by its JWE
     * {@code kid}. Keys are typically kept together during a recipient-key
     * rotation.
     *
     * @param keyring the validated recipient private keys
     * @return this builder
     * @throws IllegalArgumentException if the keyring is null or empty
     */
    public PolicyDecisionPointBuilder withSecretsDecryptionKeyring(Keyring keyring) {
        if (keyring == null) {
            throw new IllegalArgumentException(ERROR_DECRYPTION_KEY_MUST_NOT_BE_NULL);
        }
        if (keyring.privateKeysByKeyId().isEmpty()) {
            throw new IllegalArgumentException(ERROR_DECRYPTION_KEYRING_MUST_NOT_BE_EMPTY);
        }
        this.secretsDecryptionKeyring = keyring;
        return this;
    }

    /**
     * Opts into accepting configurations whose secrets are not sealed.
     * <p>
     * By default, once a {@link #withSecretsDecryptionKey decryption key} is
     * configured, a configuration carrying secrets in cleartext is rejected as it is
     * ingested. This opt-in relaxes that check for trusted or development
     * environments and logs a warning. It has no effect when no decryption key is
     * configured.
     *
     * @return this builder
     */
    public PolicyDecisionPointBuilder acceptUnencryptedSecrets() {
        this.acceptUnencryptedSecrets = true;
        log.warn(WARN_ACCEPTING_UNENCRYPTED_SECRETS);
        return this;
    }

    /**
     * Loads policies from a filesystem directory. The directory should contain
     * pdp.json (optional) and .sapl files.
     * Changes are monitored and hot-reloaded.
     *
     * @param directoryPath
     * the path to the policy directory
     *
     * @return this builder
     */
    public PolicyDecisionPointBuilder withDirectorySource(Path directoryPath) {
        return withConfigurationSource(new DirectoryPDPConfigurationSource(directoryPath));
    }

    /**
     * Loads policies from a filesystem directory with a custom PDP ID.
     * <p>
     * The configuration ID is determined from pdp.json if present, otherwise
     * auto-generated in the format:
     * {@code dir:<path>@<timestamp>}
     * </p>
     *
     * @param directoryPath
     * the path to the policy directory
     * @param pdpId
     * the PDP identifier
     *
     * @return this builder
     */
    public PolicyDecisionPointBuilder withDirectorySource(Path directoryPath, String pdpId) {
        return withConfigurationSource(new DirectoryPDPConfigurationSource(directoryPath, pdpId));
    }

    /**
     * Loads policies from multiple subdirectories, where each subdirectory
     * represents a separate PDP configuration. The
     * subdirectory name becomes the PDP ID. Changes are monitored and hot-reloaded.
     * <p>
     * Configuration IDs are determined from pdp.json in each subdirectory, or
     * auto-generated if not present.
     * </p>
     *
     * @param directoryPath
     * the root directory containing PDP subdirectories
     *
     * @return this builder
     */
    public PolicyDecisionPointBuilder withMultiDirectorySource(Path directoryPath) {
        return withConfigurationSource(new MultiDirectoryPDPConfigurationSource(directoryPath));
    }

    /**
     * Loads policies from multiple subdirectories, with optional root-level files
     * as "default" PDP.
     * <p>
     * Configuration IDs are determined from pdp.json in each subdirectory (or
     * root), or auto-generated if not present.
     * </p>
     *
     * @param directoryPath
     * the root directory containing PDP subdirectories
     * @param includeRootFiles
     * if true, root-level .sapl and pdp.json files are loaded as "default" PDP
     *
     * @return this builder
     */
    public PolicyDecisionPointBuilder withMultiDirectorySource(Path directoryPath, boolean includeRootFiles) {
        return withConfigurationSource(new MultiDirectoryPDPConfigurationSource(directoryPath, includeRootFiles));
    }

    /**
     * Loads policies from bundle files (.saplbundle) in a directory. Each bundle
     * represents a separate PDP
     * configuration. Changes are monitored and hot-reloaded.
     * <p>
     * The security policy determines how bundle signatures are verified. Use
     * {@link BundleSecurityPolicy#builder(java.security.PublicKey)} for
     * production environments.
     * </p>
     * <p>
     * Each bundle carries its {@code configurationId} in the bundle manifest.
     * The PDP ID is derived from the
     * bundle filename (minus the .saplbundle extension).
     * </p>
     *
     * @param bundleDirectoryPath
     * the path to the directory containing .saplbundle files
     * @param securityPolicy
     * the security policy for bundle signature verification
     *
     * @return this builder
     */
    public PolicyDecisionPointBuilder withBundleDirectorySource(Path bundleDirectoryPath,
            BundleSecurityPolicy securityPolicy) {
        return withConfigurationSource(new BundlePDPConfigurationSource(bundleDirectoryPath, securityPolicy));
    }

    /**
     * Loads policies from a remote HTTP server that serves {@code .saplbundle}
     * files. Each configured PDP ID is fetched independently with change
     * detection via HTTP conditional requests (ETag).
     *
     * @param config
     * the remote bundle source configuration
     *
     * @return this builder
     */
    public PolicyDecisionPointBuilder withRemoteBundleSource(RemoteBundleSourceConfig config) {
        return withConfigurationSource(new RemoteBundlePDPConfigurationSource(config, realmSequenceStore));
    }

    /**
     * Sets the store that holds the realm index anti-rollback sequence for
     * {@code REMOTE_BUNDLES} in realm ({@code MULTI}) mode. Defaults to
     * {@link InMemoryRealmSequenceStore}, which keeps the baseline only in memory
     * and so resets on restart. Provide a persistent implementation to preserve
     * the anti-rollback baseline across restarts. Must be set before
     * {@link #withRemoteBundleSource(RemoteBundleSourceConfig)}.
     *
     * @param realmSequenceStore
     * the store to use
     *
     * @return this builder
     */
    public PolicyDecisionPointBuilder withRealmSequenceStore(RealmSequenceStore realmSequenceStore) {
        this.realmSequenceStore = Objects.requireNonNull(realmSequenceStore, ERROR_REALM_SEQUENCE_STORE_NULL);
        return this;
    }

    /**
     * Loads policies from classpath resources. This is useful for embedded policies
     * shipped with your application.
     * Supports both single-PDP (root-level files) and multi-PDP (subdirectories)
     * layouts.
     * <p>
     * Configuration IDs are determined from pdp.json if present, otherwise
     * auto-generated in the format:
     * {@code res:<path>}
     * </p>
     *
     * @param resourcePath
     * the classpath resource path (e.g., "/policies")
     *
     * @return this builder
     */
    public PolicyDecisionPointBuilder withResourcesSource(String resourcePath) {
        return withConfigurationSource(new ResourcesPDPConfigurationSource(resourcePath));
    }

    /**
     * Loads policies from the default classpath resource path "/policies".
     * <p>
     * Configuration IDs are determined from pdp.json if present, otherwise
     * auto-generated in the format:
     * {@code res:<path>}
     * </p>
     *
     * @return this builder
     */
    public PolicyDecisionPointBuilder withResourcesSource() {
        return withConfigurationSource(new ResourcesPDPConfigurationSource());
    }

    /**
     * Loads a configuration from a bundle byte array. This is useful for receiving
     * bundles via HTTP uploads or message
     * queues.
     * <p>
     * The security policy determines how bundle signatures are verified. Use
     * {@link BundleSecurityPolicy#builder(java.security.PublicKey)} for
     * production environments.
     * </p>
     * <p>
     * The bundle carries its {@code configurationId} in the bundle manifest.
     * </p>
     *
     * @param bundleBytes
     * the bundle data
     * @param pdpId
     * the PDP identifier
     * @param securityPolicy
     * the security policy for bundle signature verification
     *
     * @return this builder
     * @throws IllegalStateException if this PDP id already has an initial configuration
     */
    public PolicyDecisionPointBuilder withBundle(byte[] bundleBytes, String pdpId,
            BundleSecurityPolicy securityPolicy) {
        return registerConfiguration(pdpId, () -> BundleParser.parse(bundleBytes, pdpId, securityPolicy));
    }

    /**
     * Loads a configuration from a bundle input stream. This is useful for
     * receiving bundles via HTTP uploads.
     * <p>
     * The security policy determines how bundle signatures are verified. Use
     * {@link BundleSecurityPolicy#builder(java.security.PublicKey)} for
     * production environments.
     * </p>
     * <p>
     * The bundle carries its {@code configurationId} in the bundle manifest.
     * </p>
     *
     * @param bundleStream
     * the bundle input stream
     * @param pdpId
     * the PDP identifier
     * @param securityPolicy
     * the security policy for bundle signature verification
     *
     * @return this builder
     * @throws IllegalStateException if this PDP id already has an initial configuration
     */
    public PolicyDecisionPointBuilder withBundle(InputStream bundleStream, String pdpId,
            BundleSecurityPolicy securityPolicy) {
        return registerConfiguration(pdpId, () -> BundleParser.parse(bundleStream, pdpId, securityPolicy));
    }

    /**
     * Loads a configuration from a bundle file path.
     * <p>
     * The security policy determines how bundle signatures are verified. Use
     * {@link BundleSecurityPolicy#builder(java.security.PublicKey)} for
     * production environments.
     * </p>
     * <p>
     * The bundle carries its {@code configurationId} in the bundle manifest.
     * </p>
     *
     * @param bundlePath
     * the path to the .saplbundle file
     * @param pdpId
     * the PDP identifier
     * @param securityPolicy
     * the security policy for bundle signature verification
     *
     * @return this builder
     * @throws IllegalStateException if this PDP id already has an initial configuration
     */
    public PolicyDecisionPointBuilder withBundle(Path bundlePath, String pdpId, BundleSecurityPolicy securityPolicy) {
        return registerConfiguration(pdpId, () -> BundleParser.parse(bundlePath, pdpId, securityPolicy));
    }

    /**
     * Loads a pre-built PDP configuration. This is useful when you have already
     * constructed a configuration
     * programmatically.
     *
     * @param configuration
     * the PDP configuration
     *
     * @return this builder
     * @throws IllegalStateException if this PDP id already has an initial configuration
     */
    public PolicyDecisionPointBuilder withConfiguration(PDPConfiguration configuration) {
        return registerConfiguration(configuration.pdpId(), () -> configuration);
    }

    /**
     * Sets the combining algorithm for the default PDP configuration.
     * If not set, {@link CombiningAlgorithm#DEFAULT} is used.
     *
     * @param algorithm the combining algorithm
     * @return this builder
     */
    public PolicyDecisionPointBuilder withCombiningAlgorithm(CombiningAlgorithm algorithm) {
        this.combiningAlgorithm = algorithm;
        return this;
    }

    /**
     * Adds a policy document to the default PDP configuration.
     *
     * @param policyDocument the SAPL policy document text
     * @return this builder
     * @throws IllegalStateException if the default PDP already has an explicit configuration
     */
    public PolicyDecisionPointBuilder withPolicy(String policyDocument) {
        return withPolicies(policyDocument);
    }

    /**
     * Adds multiple policy documents to the default PDP configuration.
     *
     * @param policyDocuments the SAPL policy document texts
     * @return this builder
     * @throws IllegalStateException if the default PDP already has an explicit configuration
     */
    public PolicyDecisionPointBuilder withPolicies(String... policyDocuments) {
        if (this.policyDocuments.isEmpty() && policyDocuments.length > 0) {
            requireUnconfiguredPdp(DEFAULT_PDP_ID);
        }
        this.policyDocuments.addAll(List.of(policyDocuments));
        return this;
    }

    /**
     * Builds the PDP and all related components.
     *
     * @return the PDP components including the PDP and configuration register
     * @throws IllegalStateException if function library initialization fails,
     * if an attribute broker is given without its attribute repository
     * registry and without {@link #withNoRepositories()}, or if both a
     * registry and {@link #withNoRepositories()} are given
     * @throws PipLoadException if PIP loading into the attribute broker
     * fails
     */
    public PDPComponents build() {
        requireConsistentAttributeRepositories();
        // Default the timestamp source to the temporal clock unless the caller opted
        // into a separate one.
        val resolvedTimestampSource = timestampSource != null ? timestampSource : clock;
        val ownsResolvedSource      = ownsTimestampSource;
        val resolvedBroker          = resolveAttributeBroker(resolvedTimestampSource);
        val attributeBroker         = resolvedBroker.broker();
        val pluginsSource           = resolvePluginsSource();
        val ownsPluginsSource       = externalPluginsSource == null;
        val voterSource             = new PdpVoterSource(pluginsSource, clock, extensionsProcessor,
                resolvedBroker.attributeRepositoryRegistry());
        // Wrap the configured source so secrets are unsealed at the source
        // boundary. Downstream, the compiler included, only ever sees cleartext.
        val effectiveSource = configurationSource != null
                ? new SecretsUnsealingSource(configurationSource, unsealingKeyring(), acceptsUnsealedSecrets())
                : null;
        val blockingPdp     = new MultiplexingBlockingPolicyDecisionPoint(voterSource, attributeBroker,
                resolveIdFactory(), resolvedTimestampSource);

        try {
            val configurations = new ArrayList<>(initialConfigurations.values());
            if (!policyDocuments.isEmpty()) {
                configurations.add(embeddedConfiguration());
            }

            // Fail-fast validation of the initial configurations requires the plugins to
            // be available, so they compile synchronously here rather than being deferred.
            // A PDP cannot be built before its plugins source has delivered a snapshot.
            val plugins = voterSource.getPlugins();
            if (plugins == null) {
                throw new IllegalStateException(ERROR_NO_PLUGINS_AVAILABLE);
            }

            // Initial configurations are fail-fast: a compile failure leaves the voter
            // in ERROR, which is surfaced here as a build failure rather than a PDP that
            // silently starts denied.
            for (val config : configurations) {
                val unsealed = unsealSecrets(config);
                voterSource.loadConfiguration(unsealed);
                requireInitialConfigurationLoaded(voterSource, unsealed);
            }

            if (effectiveSource != null) {
                effectiveSource.subscribe(voterSource::handle);
            }

            return new PDPComponents(blockingPdp, voterSource, plugins.functionBroker(), attributeBroker,
                    effectiveSource, resolvedTimestampSource, ownsResolvedSource, plugins.decisionInterceptors(),
                    plugins.lifecycleListeners(), pluginsSource, ownsPluginsSource,
                    resolvedBroker.ownedAttributeRepositoryRegistry());
        } catch (RuntimeException | Error e) {
            // A failed build never transfers ownership to PDPComponents, so close what this
            // builder created.
            closeQuietly(voterSource);
            if (effectiveSource != null) {
                closeQuietly(effectiveSource);
            }
            if (ownsPluginsSource) {
                closeQuietly(pluginsSource);
            }
            if (ownsResolvedSource && resolvedTimestampSource instanceof AutoCloseable closeableSource) {
                closeQuietly(closeableSource);
            }
            if (externalAttributeBroker == null) {
                closeQuietly(attributeBroker);
            }
            if (resolvedBroker.ownedAttributeRepositoryRegistry() != null) {
                closeQuietly(resolvedBroker.ownedAttributeRepositoryRegistry());
            }
            throw e;
        }
    }

    private void closeQuietly(AutoCloseable resource) {
        try {
            resource.close();
        } catch (Exception e) {
            log.warn(WARN_ERROR_CLOSING_RESOURCE, resource.getClass().getSimpleName(), e.getMessage());
        }
    }

    private PolicyDecisionPointBuilder registerConfiguration(String pdpId, Supplier<PDPConfiguration> configuration) {
        requireUnconfiguredPdp(pdpId);
        initialConfigurations.put(pdpId, configuration.get());
        return this;
    }

    private void requireUnconfiguredPdp(String pdpId) {
        if (initialConfigurations.containsKey(pdpId) || (DEFAULT_PDP_ID.equals(pdpId) && !policyDocuments.isEmpty())) {
            throw new IllegalStateException(ERROR_INITIAL_CONFIGURATION_ALREADY_SET.formatted(pdpId));
        }
    }

    private PDPConfiguration embeddedConfiguration() {
        val algorithm    = combiningAlgorithm != null ? combiningAlgorithm : CombiningAlgorithm.DEFAULT;
        val documents    = List.copyOf(policyDocuments);
        val data         = new PdpData(Value.EMPTY_OBJECT, Value.EMPTY_OBJECT);
        val unidentified = new PDPConfiguration(DEFAULT_PDP_ID, "unidentified", algorithm, documents, data);
        val derivedId    = ConfigurationIds.derive("embedded", ConfigurationIds.entriesOf(unidentified));
        return new PDPConfiguration(DEFAULT_PDP_ID, derivedId, algorithm, documents, data);
    }

    private static void requireInitialConfigurationLoaded(PdpVoterSource voterSource, PDPConfiguration configuration) {
        val status = voterSource.getPdpStatus(configuration.pdpId()).orElse(null);
        if (status != null && status.state() == PdpState.ERROR) {
            throw new PDPConfigurationException(
                    ERROR_INITIAL_CONFIGURATION_FAILED.formatted(configuration.pdpId(), status.lastError()));
        }
    }

    private PDPConfiguration unsealSecrets(PDPConfiguration configuration) {
        return SecretsUnsealing.process(unsealingKeyring(), acceptsUnsealedSecrets(), configuration);
    }

    /**
     * Without a decryption key the keyring is empty, so a sealed secret cannot be
     * unsealed and its configuration is refused instead of reaching a PIP
     * sealed.
     */
    private Keyring unsealingKeyring() {
        return secretsDecryptionKeyring != null ? secretsDecryptionKeyring : Keyring.of();
    }

    /** Secrets in clear text are accepted without a decryption key or with the opt-in. */
    private boolean acceptsUnsealedSecrets() {
        return secretsDecryptionKeyring == null || acceptUnencryptedSecrets;
    }

    private PluginsSource resolvePluginsSource() {
        if (externalPluginsSource != null) {
            return externalPluginsSource;
        }
        val broker = externalFunctionBroker != null ? externalFunctionBroker
                : buildFunctionBroker(functionCacheSize, includeDefaultFunctionLibraries, functionLibraries);
        val bundle = new PluginsBundle(broker, List.copyOf(decisionInterceptors), List.copyOf(lifecycleListeners));
        return new StaticPluginsSource(bundle);
    }

    /**
     * Builds a {@link FunctionBroker} with the given configuration. Shared
     * by both this builder and external assemblers (for example the Spring
     * Boot auto-configuration) so the construction logic stays in a single
     * place.
     *
     * @param functionCacheSize maximum function result cache entries. Zero
     * turns the cache off. Values less than zero use the broker's default.
     * @param includeDefaultFunctionLibraries whether to load the SAPL
     * default libraries
     * @param additionalFunctionLibraries additional library instances to load
     * @return a fully configured function broker
     */
    public static FunctionBroker buildFunctionBroker(int functionCacheSize, boolean includeDefaultFunctionLibraries,
            List<?> additionalFunctionLibraries) {
        val functionBroker = functionCacheSize >= 0 ? new DefaultFunctionBroker(functionCacheSize)
                : new DefaultFunctionBroker();

        if (includeDefaultFunctionLibraries) {
            for (val lib : DefaultLibraries.defaults()) {
                functionBroker.load(lib);
            }
        }

        for (val lib : additionalFunctionLibraries) {
            functionBroker.load(lib);
        }

        return functionBroker;
    }

    /**
     * The resolved attribute broker with the attribute repository registry a
     * configuration is checked against, and the registry the builder created
     * so that {@link PDPComponents} can close it. A broker or a registry of
     * the caller stays with the caller, so the owned registry is {@code null}
     * then.
     */
    private record ResolvedBroker(
            AttributeBroker broker,
            @Nullable AttributeRepositoryRegistry attributeRepositoryRegistry,
            @Nullable AttributeRepositoryRegistry ownedAttributeRepositoryRegistry) {}

    private void requireConsistentAttributeRepositories() {
        if (noRepositories && externalAttributeRepositoryRegistry != null) {
            throw new IllegalStateException(ERROR_REGISTRY_WITH_NO_REPOSITORIES);
        }
        if (externalAttributeBroker != null && !noRepositories && externalAttributeRepositoryRegistry == null) {
            throw new IllegalStateException(ERROR_ATTRIBUTE_BROKER_WITHOUT_REPOSITORIES);
        }
    }

    private ResolvedBroker resolveAttributeBroker(InstantSource timestampSource) {
        if (externalAttributeBroker != null) {
            return new ResolvedBroker(externalAttributeBroker, externalAttributeRepositoryRegistry, null);
        }
        if (noRepositories) {
            return new ResolvedBroker(attributeBrokerOn(timestampSource, null), null, null);
        }
        if (externalAttributeRepositoryRegistry != null) {
            return new ResolvedBroker(attributeBrokerOn(timestampSource, externalAttributeRepositoryRegistry),
                    externalAttributeRepositoryRegistry, null);
        }
        val ownedRegistry = AttributeRepositoryRegistry.builder().build();
        try {
            return new ResolvedBroker(attributeBrokerOn(timestampSource, ownedRegistry), ownedRegistry, ownedRegistry);
        } catch (RuntimeException e) {
            closeQuietly(ownedRegistry);
            throw e;
        }
    }

    private PolicyInformationPointAttributeBroker attributeBrokerOn(InstantSource timestampSource,
            @Nullable AttributeRepositoryRegistry attributeRepositoryRegistry) {
        return buildPolicyInformationPointAttributeBroker(clock, timestampSource, mapper,
                includeDefaultPolicyInformationPoints, policyInformationPoints, attributeRepositoryRegistry);
    }

    /**
     * Builds an {@link PolicyInformationPointAttributeBroker} configured with the
     * SAPL default PIPs (when {@code includeDefaults} is true) and any
     * additional PIPs passed in. Shared by this builder and external
     * assemblers (for example the Spring Boot auto-configuration) so
     * the construction logic stays in a single place.
     *
     * @param clock clock used by the time-based PIPs and the
     * {@link TimeScheduler}
     * @param mapper JSON mapper used by the {@link BlockingWebClient}
     * for HTTP-based PIPs
     * @param includeDefaults whether to load the SAPL default PIPs
     * (HTTP, JWT, time, X.509)
     * @param additionalPips additional PIP instances to load on top of
     * the defaults
     * @return a fully configured attribute broker
     * @throws PipLoadException if a PIP fails to load
     */
    public static PolicyInformationPointAttributeBroker buildPolicyInformationPointAttributeBroker(Clock clock,
            JsonMapper mapper, boolean includeDefaults, List<Object> additionalPips) {
        return buildPolicyInformationPointAttributeBroker(clock, mapper, includeDefaults, additionalPips, null);
    }

    /**
     * Same as the 4-arg overload, with the attribute repository instances
     * for invocations that have no matching PIP. Without a registry the
     * broker surfaces {@link Value#UNDEFINED} for unmatched invocations.
     *
     * @param clock clock used by the time-based PIPs and the
     * {@link TimeScheduler}
     * @param mapper JSON mapper used by the {@link BlockingWebClient}
     * for HTTP-based PIPs
     * @param includeDefaults whether to load the SAPL default PIPs
     * (HTTP, JWT, time, X.509)
     * @param additionalPips additional PIP instances to load on top of
     * the defaults
     * @param attributeRepositoryRegistry the attribute repository instances
     * for unmatched invocations, or {@code null} for none
     * @return a fully configured attribute broker
     * @throws PipLoadException if a PIP fails to load
     */
    public static PolicyInformationPointAttributeBroker buildPolicyInformationPointAttributeBroker(Clock clock,
            JsonMapper mapper, boolean includeDefaults, List<Object> additionalPips,
            @Nullable AttributeRepositoryRegistry attributeRepositoryRegistry) {
        return buildPolicyInformationPointAttributeBroker(clock, clock, mapper, includeDefaults, additionalPips,
                attributeRepositoryRegistry);
    }

    /**
     * Same as the 5-arg overload, but with an explicit timestamp source for the
     * broker's attribute value-arrival stamps, kept separate from the temporal
     * {@code clock} that drives the time-based PIPs.
     *
     * @param clock clock used by the time-based PIPs and the
     * {@link TimeScheduler}
     * @param timestampSource source for attribute value-arrival timestamps
     * @param mapper JSON mapper used by the {@link BlockingWebClient} for
     * HTTP-based PIPs
     * @param includeDefaults whether to load the SAPL default PIPs (HTTP, JWT,
     * time, X.509)
     * @param additionalPips additional PIP instances to load on top of the
     * defaults
     * @param attributeRepositoryRegistry the attribute repository instances
     * for unmatched invocations, or {@code null} for none
     * @return a fully configured attribute broker
     * @throws PipLoadException if a PIP fails to load
     */
    public static PolicyInformationPointAttributeBroker buildPolicyInformationPointAttributeBroker(Clock clock,
            InstantSource timestampSource, JsonMapper mapper, boolean includeDefaults, List<Object> additionalPips,
            @Nullable AttributeRepositoryRegistry attributeRepositoryRegistry) {
        val broker    = new PolicyInformationPointAttributeBroker(attributeRepositoryRegistry, timestampSource);
        val scheduler = new RealTimeScheduler(clock);

        if (includeDefaults) {
            val httpClient  = httpClientOfDefaultPips();
            val webClient   = new BlockingWebClient(mapper, httpClient);
            val keyProvider = new JWTKeyProvider(httpClient, clock);

            broker.load(new TimePolicyInformationPoint(clock, scheduler));
            broker.load(new X509PolicyInformationPoint(clock, scheduler));
            broker.load(new HttpPolicyInformationPoint(webClient));
            broker.load(new JWTPolicyInformationPoint(keyProvider, clock, scheduler));
        }

        for (val pip : additionalPips) {
            broker.load(pip);
        }

        return broker;
    }

    // The TCP connect cap, so that a stalled remote PIP host does not hang the
    // calling decision indefinitely.
    static HttpClient httpClientOfDefaultPips() {
        return HttpClient.newBuilder().connectTimeout(HTTP_CONNECT_TIMEOUT).build();
    }

    private IdFactory resolveIdFactory() {
        return idFactory != null ? idFactory : new ThreadLocalRandomIdFactory();
    }

}
