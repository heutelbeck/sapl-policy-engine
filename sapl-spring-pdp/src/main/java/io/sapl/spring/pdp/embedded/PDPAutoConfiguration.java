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
package io.sapl.spring.pdp.embedded;

import static io.sapl.functions.libraries.crypto.CryptoConstants.ALGORITHM_ED25519;
import static io.sapl.pdp.PolicyDecisionPointBuilder.buildFunctionBroker;
import static io.sapl.pdp.PolicyDecisionPointBuilder.buildPolicyInformationPointAttributeBroker;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.NoSuchAlgorithmException;
import java.security.PublicKey;
import java.security.spec.InvalidKeySpecException;
import java.security.spec.X509EncodedKeySpec;
import java.text.ParseException;
import java.time.Clock;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.ssl.DefaultSslBundleRegistry;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.core.env.Environment;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.ImportRuntimeHints;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Role;

import com.nimbusds.jose.jwk.OctetKeyPair;

import io.sapl.api.attributes.PolicyInformationPoint;
import io.sapl.api.functions.FunctionBroker;
import io.sapl.api.functions.FunctionLibrary;
import io.sapl.api.functions.FunctionLibraryProvider;
import io.sapl.api.pdp.DecisionInterceptor;
import io.sapl.api.pdp.SubscriptionLifecycleListener;
import io.sapl.attributes.broker.AttributeBroker;
import io.sapl.attributes.repository.AttributeRepositoryRegistry;
import io.sapl.extensions.attributerepository.AttributeRepositoryFactory;
import io.sapl.attributes.broker.pip.PolicyInformationPointAttributeBroker;
import io.sapl.functions.libraries.crypto.PemUtils;
import io.sapl.pdp.MultiplexingBlockingPolicyDecisionPoint;
import io.sapl.pdp.CoarseClock;
import io.sapl.pdp.IdFactory;
import io.sapl.pdp.ThreadLocalRandomIdFactory;
import io.sapl.pdp.configuration.EmptyExtensionsProcessor;
import io.sapl.pdp.configuration.ExtensionsProcessor;
import io.sapl.pdp.configuration.PdpVoterSource;
import io.sapl.pdp.configuration.bundle.BundleSecurityPolicy;
import io.sapl.pdp.configuration.source.BundlePDPConfigurationSource;
import io.sapl.pdp.configuration.source.DirectoryPDPConfigurationSource;
import io.sapl.pdp.configuration.source.MultiDirectoryPDPConfigurationSource;
import io.sapl.pdp.configuration.source.PDPConfigurationSource;
import io.sapl.pdp.configuration.source.PdpIdValidator;
import io.sapl.pdp.configuration.source.RemoteBundlePDPConfigurationSource;
import io.sapl.pdp.configuration.source.RemoteBundleSourceConfig;
import io.sapl.pdp.configuration.source.ResourcesPDPConfigurationSource;
import io.sapl.pdp.configuration.source.SecretsUnsealingSource;
import io.sapl.pdp.plugins.PluginsBundle;
import io.sapl.pdp.plugins.PluginsSource;
import io.sapl.pdp.plugins.StaticPluginsSource;
import io.sapl.reactive.api.pdp.ReactivePolicyDecisionPoint;
import io.sapl.reactive.pdp.DelegatingReactivePolicyDecisionPoint;
import io.sapl.secrets.Keyring;
import io.sapl.spring.pdp.embedded.EmbeddedPDPProperties.BundleSecurityProperties;
import io.sapl.spring.pdp.embedded.EmbeddedPDPProperties.SecretsProperties;

import lombok.extern.slf4j.Slf4j;
import lombok.val;

import tools.jackson.databind.json.JsonMapper;

/**
 * Auto-configuration for the embedded Policy Decision Point.
 * <p>
 * Each top-level collaborator of the PDP is exposed as its own Spring
 * bean so the container manages each lifecycle individually:
 * {@link FunctionBroker}, {@link AttributeBroker},
 * {@link PDPConfigurationSource}, {@link PdpVoterSource},
 * {@link IdFactory}, and the {@link ReactivePolicyDecisionPoint} itself. Beans
 * that hold real resources implement {@link AutoCloseable} (the voter
 * source and the configuration source). Spring invokes their
 * {@code close()} method on context shutdown.
 * <p>
 * Every bean is declared {@link ConditionalOnMissingBean} so an
 * application can replace any single piece (for example a custom
 * {@link FunctionBroker} pre-loaded with proprietary libraries)
 * without having to opt out of the rest of the auto-configuration. To
 * disable the embedded PDP entirely, set
 * {@code io.sapl.pdp.embedded.enabled=false}.
 * <p>
 * The auto-configuration discovers and registers:
 * <ul>
 * <li>Custom function libraries (beans annotated with
 * {@link FunctionLibrary})</li>
 * <li>Custom policy information points (beans annotated with
 * {@link PolicyInformationPoint})</li>
 * <li>Decision interceptors (beans implementing
 * {@link DecisionInterceptor})</li>
 * <li>Subscription lifecycle listeners (beans implementing
 * {@link SubscriptionLifecycleListener})</li>
 * <li>Multi-tenant routing via the {@code pdpId}-form methods on
 * {@link ReactivePolicyDecisionPoint}</li>
 * </ul>
 * <p>
 * Configuration is controlled via {@link EmbeddedPDPProperties} with prefix
 * {@code io.sapl.pdp.embedded}.
 */
@Slf4j
@AutoConfiguration
@ImportRuntimeHints(SaplOperatorRuntimeHints.class)
@EnableConfigurationProperties(EmbeddedPDPProperties.class)
@ConditionalOnClass(name = "io.sapl.pdp.PolicyDecisionPointBuilder")
@ConditionalOnProperty(prefix = "io.sapl.pdp.embedded", name = "enabled", havingValue = "true", matchIfMissing = true)
public class PDPAutoConfiguration {

    static final String ATTRIBUTE_REPOSITORIES_PREFIX = "io.sapl.pdp.embedded.attribute-repositories";

    static final String ERROR_FAILED_TO_PARSE_KEY_IN_CATALOGUE = "Failed to parse public key '%s' in key catalogue.";
    static final String ERROR_FAILED_TO_PARSE_PUBLIC_KEY       = "Failed to parse Ed25519 public key.";
    static final String ERROR_FAILED_TO_READ_PUBLIC_KEY        = "Failed to read public key from: %s.";
    static final String ERROR_FAILED_TO_READ_SECRETS_KEY       = "Failed to read a secrets decryption key.";
    static final String ERROR_INVALID_SECRETS_KEY_ENTRY        = "Secrets decryption key lists must not contain null or blank entries.";

    @Bean
    @ConditionalOnMissingBean
    @Role(BeanDefinition.ROLE_INFRASTRUCTURE)
    Clock clock() {
        return Clock.systemUTC();
    }

    /**
     * Source for observability timestamps (decision trace, attribute value
     * freshness). Defaults to the temporal {@code clock}. When
     * {@code io.sapl.pdp.embedded.coarseTimestamps=true}, a coarse-resolution
     * cached clock is used instead, which is cheaper per decision at high
     * throughput at the cost of coarser timestamp precision. The coarse clock is
     * owned by the application context and closed on shutdown.
     */
    @Bean
    @Role(BeanDefinition.ROLE_INFRASTRUCTURE)
    @ConditionalOnMissingBean(name = "timestampSource")
    InstantSource timestampSource(EmbeddedPDPProperties properties, Clock clock) {
        if (properties.isCoarseTimestamps()) {
            log.debug("Using coarse-resolution clock for observability timestamps.");
            return new CoarseClock();
        }
        return clock;
    }

    @Bean
    @ConditionalOnMissingBean
    @Role(BeanDefinition.ROLE_INFRASTRUCTURE)
    IdFactory idFactory() {
        return new ThreadLocalRandomIdFactory();
    }

    @Bean
    @ConditionalOnMissingBean
    @Role(BeanDefinition.ROLE_INFRASTRUCTURE)
    FunctionBroker functionBroker(EmbeddedPDPProperties properties,
            ObjectProvider<FunctionLibraryProvider> functionLibraryProviders, ApplicationContext applicationContext) {
        val libraries = new ArrayList<Object>();
        libraries.addAll(collectFunctionLibrariesFromProviders(functionLibraryProviders));
        libraries.addAll(collectFunctionLibraries(applicationContext));
        log.debug("Building FunctionBroker: {} function libraries.", libraries.size());
        return buildFunctionBroker(properties.getFunctionCacheSize(), true, libraries);
    }

    @Bean
    @Role(BeanDefinition.ROLE_INFRASTRUCTURE)
    SecretsKeyringConfiguration secretsKeyringConfiguration(EmbeddedPDPProperties properties) {
        return loadSecretsKeyringConfiguration(properties.getSecrets());
    }

    @Bean
    @ConditionalOnMissingBean
    @Role(BeanDefinition.ROLE_INFRASTRUCTURE)
    PDPConfigurationSource pdpConfigurationSource(EmbeddedPDPProperties properties,
            SecretsKeyringConfiguration secretsConfiguration) {
        val rawPath      = PdpIdValidator.resolveHomeFolderIfPresent(properties.getPoliciesPath());
        val resolvedPath = rawPath.toAbsolutePath().normalize();

        return switch (properties.getPdpConfigType()) {
        case DIRECTORY       -> {
            log.info("Loading policies from directory: {}", resolvedPath);
            yield new DirectoryPDPConfigurationSource(rawPath);
        }
        case MULTI_DIRECTORY -> {
            log.info("Loading policies from multi-directory: {}", resolvedPath);
            yield new MultiDirectoryPDPConfigurationSource(rawPath);
        }
        case BUNDLES         -> {
            log.info("Loading policies from bundles: {}", resolvedPath);
            val securityPolicy = createBundleSecurityPolicy(properties.getBundleSecurity(), secretsConfiguration,
                    resolvedPath);
            yield new BundlePDPConfigurationSource(rawPath, securityPolicy);
        }
        case REMOTE_BUNDLES  -> {
            val props          = properties.getRemoteBundles();
            val securityPolicy = createBundleSecurityPolicy(properties.getBundleSecurity(), secretsConfiguration,
                    resolvedPath);
            val sourceConfig   = new RemoteBundleSourceConfig(props.getBaseUrl(), props.getPdpIds(),
                    RemoteBundleSourceConfig.FetchMode.valueOf(props.getMode().name()), props.getPollInterval(),
                    props.getLongPollTimeout(), props.getAuthHeaderName(), props.getAuthHeaderValue(),
                    props.isAllowInsecureTransport(), props.isFollowRedirects(), securityPolicy,
                    props.getPdpIdPollIntervals(), props.getFirstBackoff(), props.getMaxBackoff(), props.getRealm(),
                    props.getIndexPath(), props.getStaleAfterNoContact(), props.getFailClosedAfterNoContact());
            log.info("Loading policies from remote bundles: {}", sourceConfig.baseUrl());
            yield new RemoteBundlePDPConfigurationSource(sourceConfig);
        }
        case RESOURCES       -> {
            val resourcePath = properties.getPoliciesPath();
            log.info("Loading policies from resources: {}", resourcePath);
            yield new ResourcesPDPConfigurationSource(resourcePath);
        }
        };
    }

    @Bean
    @ConditionalOnMissingBean
    @Role(BeanDefinition.ROLE_INFRASTRUCTURE)
    PluginsSource pluginsSource(FunctionBroker functionBroker,
            ObjectProvider<DecisionInterceptor> decisionInterceptorProvider,
            ObjectProvider<SubscriptionLifecycleListener> lifecycleListenerProvider) {
        val decisionInterceptors = decisionInterceptorProvider.orderedStream().toList();
        val lifecycleListeners   = lifecycleListenerProvider.orderedStream().toList();
        if (!decisionInterceptors.isEmpty() || !lifecycleListeners.isEmpty()) {
            log.debug("Registering {} decision interceptors and {} lifecycle listeners.", decisionInterceptors.size(),
                    lifecycleListeners.size());
        }
        return new StaticPluginsSource(new PluginsBundle(functionBroker, decisionInterceptors, lifecycleListeners));
    }

    @Bean
    @ConditionalOnMissingBean
    @Role(BeanDefinition.ROLE_INFRASTRUCTURE)
    PdpVoterSource pdpVoterSource(PluginsSource pluginsSource, Clock clock,
            ObjectProvider<PDPConfigurationSource> sourceProvider,
            ObjectProvider<ExtensionsProcessor> extensionsProcessorProvider,
            AttributeRepositoryRegistry attributeRepositoryRegistry, SecretsKeyringConfiguration secretsConfiguration) {
        // An ExtensionsProcessor bean, when the host provides one, coordinates the deployment of host
        // extensions declared in a configuration with the configuration's activation.
        val extensionsProcessor = extensionsProcessorProvider.getIfAvailable(EmptyExtensionsProcessor::new);
        // A configuration is accepted only if its PDP id may use the attribute repository instance
        // it names, checked against the registry the attribute broker reads from.
        val voterSource = new PdpVoterSource(pluginsSource, clock, extensionsProcessor, attributeRepositoryRegistry);
        val source      = sourceProvider.getIfAvailable();
        if (source != null) {
            if (secretsConfiguration.hasKeys()) {
                new SecretsUnsealingSource(source, secretsConfiguration.keyring(),
                        secretsConfiguration.acceptUnencrypted()).subscribe(voterSource::handle);
            } else {
                source.subscribe(voterSource::handle);
            }
        }
        return voterSource;
    }

    @Bean
    @ConditionalOnMissingBean
    @Role(BeanDefinition.ROLE_INFRASTRUCTURE)
    MultiplexingBlockingPolicyDecisionPoint blockingPolicyDecisionPoint(PdpVoterSource pdpVoterSource,
            AttributeBroker attributeBroker, IdFactory idFactory, InstantSource timestampSource) {
        log.debug("Deploying embedded Policy Decision Point.");
        return new MultiplexingBlockingPolicyDecisionPoint(pdpVoterSource, attributeBroker, idFactory, timestampSource);
    }

    /**
     * Reactive adapter, only registered when {@code sapl-pdp-reactive} is on
     * the classpath. Allows consumers to exclude the reactive module without
     * breaking {@link PDPAutoConfiguration}'s class loading. The class
     * condition is evaluated by name, so the inner class (and its imports of
     * the reactive types) is not loaded when the reactive module is absent.
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "io.sapl.reactive.api.pdp.ReactivePolicyDecisionPoint")
    static class ReactiveAdapter {

        @Bean
        @ConditionalOnMissingBean
        @Role(BeanDefinition.ROLE_INFRASTRUCTURE)
        ReactivePolicyDecisionPoint reactivePolicyDecisionPoint(MultiplexingBlockingPolicyDecisionPoint blockingPdp) {
            return new DelegatingReactivePolicyDecisionPoint(blockingPdp);
        }
    }

    @Bean
    @ConditionalOnMissingBean
    @Role(BeanDefinition.ROLE_INFRASTRUCTURE)
    PolicyInformationPointAttributeBroker policyInformationPointAttributeBroker(JsonMapper mapper, Clock clock,
            InstantSource timestampSource, ApplicationContext applicationContext,
            AttributeRepositoryRegistry attributeRepositoryRegistry) {
        val pips = collectPolicyInformationPoints(applicationContext);
        log.debug("Building catalog AttributeBroker: SAPL default PIPs plus {} custom PIP instances.", pips.size());
        return buildPolicyInformationPointAttributeBroker(clock, timestampSource, mapper, true, pips,
                attributeRepositoryRegistry);
    }

    /**
     * The attribute repository instances of the settings below
     * {@value #ATTRIBUTE_REPOSITORIES_PREFIX}. Without settings it holds the
     * instance volatile, which keeps its values in memory. A further instance
     * is a database whose module is on the class path. An application replaces
     * it with a bean of its own to bring in an attribute repository that the
     * settings cannot describe.
     */
    @Bean
    @ConditionalOnMissingBean
    @Role(BeanDefinition.ROLE_INFRASTRUCTURE)
    AttributeRepositoryRegistry attributeRepositoryRegistry(Environment environment,
            ObjectProvider<SslBundles> sslBundlesProvider, EmbeddedPDPProperties properties) {
        // Without the SSL bundles of Spring Boot there is none an instance could name.
        val sslBundles = sslBundlesProvider.getIfAvailable(DefaultSslBundleRegistry::new);
        return AttributeRepositoryFactory.registry(environment, ATTRIBUTE_REPOSITORIES_PREFIX, sslBundles,
                properties.getAttributeRepository().getCapacity());
    }

    @Bean
    @Primary
    @Role(BeanDefinition.ROLE_INFRASTRUCTURE)
    @ConditionalOnMissingBean(name = "attributeBroker")
    AttributeBroker attributeBroker(PolicyInformationPointAttributeBroker policyInformationPointAttributeBroker) {
        return policyInformationPointAttributeBroker;
    }

    private BundleSecurityPolicy createBundleSecurityPolicy(BundleSecurityProperties securityProps,
            SecretsKeyringConfiguration secretsConfiguration, Path policiesPath) {
        val publicKey       = loadPublicKey(securityProps);
        val keyCatalogue    = buildKeyCatalogue(securityProps.getKeys());
        val tenantTrust     = buildTenantTrust(securityProps.getTenants());
        val unsignedTenants = new HashSet<>(securityProps.getUnsignedTenants());
        val sealingKeyIds   = secretsConfiguration.keyIds();

        if (publicKey != null || !keyCatalogue.isEmpty()) {
            log.info("Bundle signature verification enabled. Global key: {}, catalogue keys: {}, tenant bindings: {}",
                    publicKey != null, keyCatalogue.size(), tenantTrust.size());
            val builder = publicKey != null ? BundleSecurityPolicy.builder(publicKey) : BundleSecurityPolicy.builder();
            return builder.withKeyCatalogue(keyCatalogue).withTenantTrust(tenantTrust)
                    .withUnsignedTenants(unsignedTenants).withSealingKeyIds(sealingKeyIds).build();
        }

        if (securityProps.isAllowUnsigned()) {
            return BundleSecurityPolicy.builder().disableSignatureVerification().withUnsignedTenants(unsignedTenants)
                    .withSealingKeyIds(sealingKeyIds).build();
        }

        throw new BundleSecurityNotConfiguredException(policiesPath.toString());
    }

    private PublicKey loadPublicKey(BundleSecurityProperties securityProps) {
        if (securityProps.getPublicKeyPath() != null && !securityProps.getPublicKeyPath().isBlank()) {
            return loadPublicKeyFromFile(securityProps.getPublicKeyPath());
        }
        if (securityProps.getPublicKey() != null && !securityProps.getPublicKey().isBlank()) {
            return loadPublicKeyFromBase64(securityProps.getPublicKey());
        }
        return null;
    }

    private SecretsKeyringConfiguration loadSecretsKeyringConfiguration(SecretsProperties secrets) {
        try {
            val keys = new ArrayList<OctetKeyPair>();
            if (secrets.getPrivateKeyPaths() == null || secrets.getPrivateKeys() == null) {
                throw new IllegalStateException(ERROR_INVALID_SECRETS_KEY_ENTRY);
            }
            for (val keyPath : secrets.getPrivateKeyPaths()) {
                requireKeyEntry(keyPath);
                keys.add(OctetKeyPair.parse(Files.readString(Path.of(keyPath))));
            }
            for (val key : secrets.getPrivateKeys()) {
                requireKeyEntry(key);
                keys.add(OctetKeyPair.parse(key));
            }
            val keyring = Keyring.of(keys);
            if (!keys.isEmpty()) {
                log.info("Bundle secrets decryption ENABLED with {} X25519 recipient key(s).", keys.size());
            }
            return new SecretsKeyringConfiguration(keyring, secrets.isAcceptUnencrypted());
        } catch (IOException | ParseException e) {
            throw new IllegalStateException(ERROR_FAILED_TO_READ_SECRETS_KEY, e);
        }
    }

    private static void requireKeyEntry(String key) {
        if (key == null || key.isBlank()) {
            throw new IllegalStateException(ERROR_INVALID_SECRETS_KEY_ENTRY);
        }
    }

    private PublicKey loadPublicKeyFromFile(String keyPath) {
        try {
            val keyBytes = PemUtils.decodePemFromFile(Path.of(keyPath));
            return buildEd25519PublicKey(keyBytes);
        } catch (IOException | NoSuchAlgorithmException | InvalidKeySpecException e) {
            throw new IllegalStateException(ERROR_FAILED_TO_READ_PUBLIC_KEY.formatted(keyPath), e);
        }
    }

    private PublicKey loadPublicKeyFromBase64(String base64Key) {
        return parsePublicKey(base64Key);
    }

    private PublicKey parsePublicKey(String keyContent) {
        try {
            byte[] keyBytes;
            if (keyContent.contains("BEGIN")) {
                keyBytes = PemUtils.decodePem(keyContent);
            } else {
                keyBytes = Base64.getDecoder().decode(keyContent.replaceAll("\\s", ""));
            }
            return buildEd25519PublicKey(keyBytes);
        } catch (NoSuchAlgorithmException | InvalidKeySpecException | IllegalArgumentException e) {
            throw new IllegalStateException(ERROR_FAILED_TO_PARSE_PUBLIC_KEY, e);
        }
    }

    private static PublicKey buildEd25519PublicKey(byte[] keyBytes)
            throws NoSuchAlgorithmException, InvalidKeySpecException {
        return KeyFactory.getInstance(ALGORITHM_ED25519).generatePublic(new X509EncodedKeySpec(keyBytes));
    }

    private Map<String, PublicKey> buildKeyCatalogue(Map<String, String> keysConfig) {
        if (keysConfig == null || keysConfig.isEmpty()) {
            return Map.of();
        }
        val catalogue = new HashMap<String, PublicKey>();
        for (val entry : keysConfig.entrySet()) {
            val keyId     = entry.getKey();
            val keyBase64 = entry.getValue();
            try {
                catalogue.put(keyId, parsePublicKey(keyBase64));
                log.debug("Loaded public key '{}' into key catalogue", keyId);
            } catch (IllegalStateException e) {
                throw new IllegalStateException(ERROR_FAILED_TO_PARSE_KEY_IN_CATALOGUE.formatted(keyId), e);
            }
        }
        return catalogue;
    }

    private Map<String, Set<String>> buildTenantTrust(Map<String, List<String>> tenantsConfig) {
        if (tenantsConfig == null || tenantsConfig.isEmpty()) {
            return Map.of();
        }
        val trust = new HashMap<String, Set<String>>();
        for (val entry : tenantsConfig.entrySet()) {
            trust.put(entry.getKey(), new HashSet<>(entry.getValue()));
        }
        return trust;
    }

    private static List<Object> collectFunctionLibraries(ApplicationContext context) {
        val libraries = new ArrayList<>();
        val beanNames = context.getBeanNamesForAnnotation(FunctionLibrary.class);
        for (val beanName : beanNames) {
            val bean = context.getBean(beanName);
            log.debug("Found function library bean: {} ({})", beanName, bean.getClass().getSimpleName());
            libraries.add(bean);
        }
        return libraries;
    }

    private List<Object> collectPolicyInformationPoints(ApplicationContext context) {
        val pips      = new ArrayList<>();
        val beanNames = context.getBeanNamesForAnnotation(PolicyInformationPoint.class);
        for (val beanName : beanNames) {
            val bean = context.getBean(beanName);
            log.debug("Found PIP bean: {} ({})", beanName, bean.getClass().getSimpleName());
            pips.add(bean);
        }
        return pips;
    }

    private static List<Object> collectFunctionLibrariesFromProviders(
            ObjectProvider<FunctionLibraryProvider> providers) {
        val libraries = new ArrayList<>();
        providers.orderedStream().forEach(provider -> {
            val providerLibraries = provider.functionLibraries();
            log.debug("Found {} function libraries from provider {}", providerLibraries.size(),
                    provider.getClass().getSimpleName());
            libraries.addAll(providerLibraries);
        });
        return libraries;
    }

}
