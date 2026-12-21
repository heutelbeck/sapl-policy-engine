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
package io.sapl.node.cli.benchmark;

import static io.sapl.api.pdp.StreamingPolicyDecisionPoint.DEFAULT_PDP_ID;
import static io.sapl.node.SaplExtensions.functionLibraries;
import static io.sapl.node.SaplExtensions.policyInformationPoints;
import static io.sapl.pdp.PolicyDecisionPointBuilder.withDefaults;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.jspecify.annotations.Nullable;

import com.fasterxml.jackson.annotation.JsonIgnore;

import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import io.sapl.api.pdp.configuration.CombiningAlgorithm;
import io.sapl.api.pdp.configuration.CombiningAlgorithm.DefaultDecision;
import io.sapl.api.pdp.configuration.CombiningAlgorithm.ErrorHandling;
import io.sapl.api.pdp.configuration.CombiningAlgorithm.VotingMode;
import io.sapl.api.pdp.configuration.PDPConfiguration;
import io.sapl.api.pdp.configuration.PdpData;
import io.sapl.node.cli.support.PolicySourceResolver.SourceKind;
import io.sapl.pdp.PDPComponents;
import io.sapl.pdp.configuration.bundle.BundleSecurityPolicy;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Serializable context for passing embedded benchmark configuration to the
 * benchmark runner.
 *
 * @param subscriptionJson the authorization subscription as a JSON string
 * @param subscriptionsJson a JSON array of subscriptions the benchmark cycles
 * through, or null for the single subscription
 * @param policiesPath absolute path to the policy directory or bundle (null
 * for built-in RBAC preset)
 * @param configType DIRECTORY, SINGLE_BUNDLE, BUNDLE_DIRECTORY or RBAC
 * @param bundleSecurityPolicy runtime trust settings for a bundle source, excluded from JSON
 */
@Slf4j
public record BenchmarkContext(
        String subscriptionJson,
        @Nullable String subscriptionsJson,
        @Nullable String policiesPath,
        String configType,
        @JsonIgnore @Nullable BundleSecurityPolicy bundleSecurityPolicy) {

    static final String ERROR_MISSING_VERIFICATION = "A bundle benchmark requires a verification policy.";

    static final String WARN_SIGNATURE_VERIFICATION_DISABLED = "Benchmark loads bundles with signature verification disabled. Measurements reflect an unauthenticated bundle source and must not be read as a security baseline.";

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private static final String RBAC_CONFIG_TYPE = "RBAC";

    private static final String RBAC_ACTION = "action";
    private static final String RBAC_RESOURCE = "foo123";

    private static final String RBAC_POLICY = """
            policy "RBAC"
            permit
                { "type" : resource.type, "action": action } in permissions[(subject.role)];
            """;

    private static final String RBAC_SUBSCRIPTION = """
            {"subject":{"username":"bob","role":"test"},"action":"write","resource":{"type":"%s"}}"""
            .formatted(RBAC_RESOURCE);

    BenchmarkContext(String subscriptionJson,
            @Nullable String subscriptionsJson,
            @Nullable String policiesPath,
            String configType) {
        this(subscriptionJson, subscriptionsJson, policiesPath, configType, null);
    }

    /**
     * Creates a context for the built-in RBAC benchmark preset. User "bob"
     * with role "test" requests "write" access to "foo123". The "test" role
     * only permits "read", so the expected result is deny.
     *
     * @return a self-contained benchmark context requiring no external files
     */
    public static BenchmarkContext rbacDefault() {
        return new BenchmarkContext(RBAC_SUBSCRIPTION, null, null, RBAC_CONFIG_TYPE);
    }

    /**
     * Builds an embedded PDP from the policy source configured in this context.
     *
     * @return the built PDP components (caller must dispose)
     * @throws IllegalArgumentException if the configuration type is unknown
     * @throws IllegalStateException if a bundle source lacks a verification policy
     */
    public PDPComponents buildEmbeddedPdp() {
        if (RBAC_CONFIG_TYPE.equals(configType)) {
            return buildRbacPdp();
        }
        val builder    = withDefaults().withFunctionLibraries(functionLibraries())
                .withPolicyInformationPoints(policyInformationPoints(MAPPER));
        val sourcePath = Path.of(policiesPath);
        val configured = switch (SourceKind.valueOf(configType)) {
                       case DIRECTORY        -> builder.withDirectorySource(sourcePath);
                       case SINGLE_BUNDLE    -> builder.withBundle(sourcePath, DEFAULT_PDP_ID, verificationPolicy());
                       case BUNDLE_DIRECTORY -> builder.withBundleDirectorySource(sourcePath, verificationPolicy());
                       };
        return configured.build();
    }

    /**
     * @return the benchmark inputs as JSON, without runtime trust settings
     * @throws JacksonException if the inputs cannot be serialized
     */
    public String toJson() {
        return MAPPER.writeValueAsString(this);
    }

    /**
     * @param json a context as {@link #toJson()} writes it
     * @return the context
     * @throws JacksonException if the JSON cannot be read as a benchmark context
     */
    public static BenchmarkContext fromJson(String json) {
        return MAPPER.readValue(json, BenchmarkContext.class);
    }

    private BundleSecurityPolicy verificationPolicy() {
        if (bundleSecurityPolicy == null) {
            throw new IllegalStateException(ERROR_MISSING_VERIFICATION);
        }
        if (!bundleSecurityPolicy.signatureRequired()) {
            log.warn(WARN_SIGNATURE_VERIFICATION_DISABLED);
        }
        return bundleSecurityPolicy;
    }

    private static PDPComponents buildRbacPdp() {
        val algorithm   = new CombiningAlgorithm(VotingMode.PRIORITY_DENY, DefaultDecision.DENY,
                ErrorHandling.PROPAGATE);
        val permissions = ObjectValue.builder().put("dev",
                Value.ofArray(Value.ofObject(Map.of("type", Value.of(RBAC_RESOURCE), RBAC_ACTION, Value.of("write"))),
                        Value.ofObject(Map.of("type", Value.of(RBAC_RESOURCE), RBAC_ACTION, Value.of("read")))))
                .put("test",
                        Value.ofArray(
                                Value.ofObject(Map.of("type", Value.of(RBAC_RESOURCE), RBAC_ACTION, Value.of("read")))))
                .build();
        val variables   = ObjectValue.builder().put("permissions", permissions).build();
        val data        = new PdpData(variables, Value.EMPTY_OBJECT);
        val config      = new PDPConfiguration("benchmark", "rbac-builtin", algorithm, List.of(RBAC_POLICY), data);
        return withDefaults().withConfiguration(config).build();
    }
}
