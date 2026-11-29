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
package io.sapl.attributes.libraries;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jwt.JWTClaimsSet;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import io.sapl.api.pdp.AuthorizationSubscription;
import io.sapl.api.pdp.Decision;
import io.sapl.api.pdp.configuration.CombiningAlgorithm;
import io.sapl.api.pdp.configuration.PDPConfiguration;
import io.sapl.api.pdp.configuration.PdpData;
import io.sapl.attributes.libraries.util.Base64DataUtil;
import io.sapl.attributes.libraries.util.JWTTestUtility;
import io.sapl.attributes.libraries.util.JsonTestUtility;
import io.sapl.attributes.libraries.util.KeyTestUtility;
import io.sapl.pdp.PolicyDecisionPointBuilder;
import lombok.val;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.security.KeyPair;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@Timeout(value = 30, unit = TimeUnit.SECONDS)
@DisplayName("Policies testing the scope claim of a JWT")
class JWTScopeClaimPolicyTests {

    private static final String IN_ON_SCOPE_TEXT = """
            policy "require valid token with admin scope"
            permit
                <jwt.token>.valid;
                "admin" in <jwt.token>.payload.scope;
            """;

    private static final String IN_ON_SPLIT_SCOPE_TEXT = """
            policy "require valid token with admin scope"
            permit
                <jwt.token>.valid;
                "admin" in patterns.split(" ", <jwt.token>.payload.scope);
            """;

    private static final String IN_ON_SCP_ARRAY = """
            policy "require valid token with admin scope"
            permit
                <jwt.token>.valid;
                "admin" in <jwt.token>.payload.scp;
            """;

    private static final String SCOPE = "scope";
    private static final String SCP   = "scp";

    private static KeyPair keyPair;
    private static String  kid;

    @BeforeAll
    static void generateKey() throws IOException, NoSuchAlgorithmException {
        keyPair = Base64DataUtil.generateRSAKeyPair();
        kid     = KeyTestUtility.kid(keyPair);
    }

    @MethodSource
    @ParameterizedTest(name = "{0}")
    @DisplayName("the operator in on a scope text matches substrings, so it also grants scope names that only contain the wanted name")
    void whenInIsAppliedToTheScopeClaimThenTextIsSearchedForSubstring(String description, String claim,
            Object claimValue, Decision expected) throws JOSEException {
        assertThat(decide(IN_ON_SCOPE_TEXT, claim, claimValue)).isEqualTo(expected);
    }

    static Stream<Arguments> whenInIsAppliedToTheScopeClaimThenTextIsSearchedForSubstring() {
        return Stream.of(arguments("scope text naming admin is granted", SCOPE, "read write admin", Decision.PERMIT),
                arguments("scope text with sysadmin-readonly contains admin and is granted", SCOPE,
                        "read sysadmin-readonly", Decision.PERMIT),
                arguments("scope text with administer-own-profile contains admin and is granted", SCOPE,
                        "read administer-own-profile", Decision.PERMIT),
                arguments("scope text without admin in any name is not granted", SCOPE, "read write", Decision.DENY),
                arguments("scope array naming admin is granted", SCOPE, List.of("read", "admin"), Decision.PERMIT),
                arguments("scope array with sysadmin-readonly only is not granted", SCOPE,
                        List.of("read", "sysadmin-readonly"), Decision.DENY),
                arguments("token without scope claim is an error", null, null, Decision.INDETERMINATE));
    }

    @MethodSource
    @ParameterizedTest(name = "{0}")
    @DisplayName("splitting the scope text at spaces first grants only the exact scope name")
    void whenScopeTextIsSplitFirstThenOnlyTheExactScopeNameIsGranted(String description, String claim,
            Object claimValue, Decision expected) throws JOSEException {
        assertThat(decide(IN_ON_SPLIT_SCOPE_TEXT, claim, claimValue)).isEqualTo(expected);
    }

    static Stream<Arguments> whenScopeTextIsSplitFirstThenOnlyTheExactScopeNameIsGranted() {
        return Stream
                .of(arguments("scope text naming admin is granted", SCOPE, "read write admin", Decision.PERMIT),
                        arguments("scope text naming admin only is granted", SCOPE, "admin", Decision.PERMIT),
                        arguments("scope text with several spaces between names is granted", SCOPE,
                                "read  write   admin", Decision.PERMIT),
                        arguments("scope text with sysadmin-readonly is not granted", SCOPE, "read sysadmin-readonly",
                                Decision.DENY),
                        arguments("scope text with administer-own-profile is not granted", SCOPE,
                                "read administer-own-profile", Decision.DENY),
                        arguments("empty scope text is not granted", SCOPE, "", Decision.DENY),
                        arguments("scope array is an error, the split needs a text", SCOPE, List.of("read", "admin"),
                                Decision.INDETERMINATE),
                        arguments("token without scope claim is an error", null, null, Decision.INDETERMINATE));
    }

    @MethodSource
    @ParameterizedTest(name = "{0}")
    @DisplayName("the operator in on a scope array grants only the exact scope name")
    void whenScopeIsAnArrayThenInGrantsOnlyTheExactScopeName(String description, String claim, Object claimValue,
            Decision expected) throws JOSEException {
        assertThat(decide(IN_ON_SCP_ARRAY, claim, claimValue)).isEqualTo(expected);
    }

    static Stream<Arguments> whenScopeIsAnArrayThenInGrantsOnlyTheExactScopeName() {
        return Stream.of(arguments("scp array naming admin is granted", SCP, List.of("read", "admin"), Decision.PERMIT),
                arguments("scp array with sysadmin-readonly only is not granted", SCP,
                        List.of("read", "sysadmin-readonly"), Decision.DENY),
                arguments("token without scp claim is an error", null, null, Decision.INDETERMINATE));
    }

    private static Decision decide(String policy, String claim, Object claimValue) throws JOSEException {
        val variables     = Value.ofObject(JsonTestUtility.publicKeyWhitelistVariablesWithConfig(kid, keyPair, null));
        val configuration = new PDPConfiguration("default", "jwt-scope", CombiningAlgorithm.DEFAULT, List.of(policy),
                new PdpData(variables, Value.EMPTY_OBJECT));
        val secrets       = ObjectValue.builder().put("jwt", signedToken(claim, claimValue)).build();
        val subscription  = new AuthorizationSubscription(Value.of("alice"), Value.of("read"), Value.of("report"),
                Value.UNDEFINED, secrets);
        try (val components = PolicyDecisionPointBuilder.withDefaults().withConfiguration(configuration).build()) {
            return components.pdp().decideOnce(subscription).decision();
        }
    }

    private static Value signedToken(String claim, Object claimValue) throws JOSEException {
        val header = new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(kid).build();
        val claims = new JWTClaimsSet.Builder().subject("alice")
                .expirationTime(Date.from(Instant.now().plusSeconds(3600)));
        if (claim != null) {
            claims.claim(claim, claimValue);
        }
        return JWTTestUtility.buildAndSignJwt(header, claims.build(), keyPair);
    }

}
