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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.security.KeyPair;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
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

    private static final String IN_ON_SCOPE_ARRAY = """
            policy "require valid token with admin scope"
            permit
                <jwt.token>.valid;
                "admin" in <jwt.token>.scopeArray;
            """;

    private static final String NOT_IN_ON_SCOPE_ARRAY = """
            policy "require valid token without blocked scope"
            permit
                <jwt.token>.valid;
                !("blocked" in <jwt.token>.scopeArray);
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
    @DisplayName("the operator in on scopeArray grants only the exact scope name")
    void whenInIsAppliedToScopeArrayThenOnlyTheExactScopeNameIsGranted(String description, Map<String, Object> claims,
            Decision expected) throws JOSEException {
        assertThat(decide(IN_ON_SCOPE_ARRAY, claims)).isEqualTo(expected);
    }

    static Stream<Arguments> whenInIsAppliedToScopeArrayThenOnlyTheExactScopeNameIsGranted() {
        return Stream.of(scope("text naming admin", "read write admin", Decision.PERMIT),
                scope("text naming admin only", "admin", Decision.PERMIT),
                scope("text with sysadmin-readonly", "read sysadmin-readonly", Decision.DENY),
                scope("text with several spaces", "  read  write   admin ", Decision.PERMIT),
                scope("text separated by a tab", "read\tadmin", Decision.DENY),
                scope("text separated by a newline", "read\nadmin", Decision.DENY),
                scope("text of spaces", "   ", Decision.DENY), scope("empty text", "", Decision.DENY),
                scope("array naming admin", List.of("read", "admin"), Decision.PERMIT),
                scope("array of a text with two names", List.of("read admin"), Decision.DENY),
                scope("array with other types", List.of("read", 42, Map.of("admin", true)), Decision.DENY),
                scope("empty array", List.of(), Decision.DENY), scope("number", 42, Decision.DENY),
                scope("object", Map.of("admin", true), Decision.DENY), scope("null", null, Decision.DENY),
                arguments("missing", Map.of(), Decision.DENY),
                arguments("only scp, an array", Map.of(SCP, List.of("read", "admin")), Decision.PERMIT),
                arguments("only scp, a text", Map.of(SCP, "read admin"), Decision.PERMIT),
                both("scp with admin, scope without", "read", Decision.DENY),
                both("scp with admin, scope an empty text", "", Decision.DENY),
                both("scp with admin, scope an empty array", List.of(), Decision.DENY),
                both("scp with admin, scope null", null, Decision.PERMIT), arguments("scope with admin, scp without",
                        Map.of(SCOPE, "admin", SCP, List.of("read")), Decision.PERMIT));
    }

    private static Arguments scope(String description, Object scope, Decision expected) {
        return arguments("scope " + description, Collections.singletonMap(SCOPE, scope), expected);
    }

    private static Arguments both(String description, Object scope, Decision expected) {
        val claims = new HashMap<String, Object>(Map.of(SCP, List.of("admin")));
        claims.put(SCOPE, scope);
        return arguments(description, claims, expected);
    }

    @MethodSource
    @ParameterizedTest(name = "{0}")
    @DisplayName("a negated test on scopeArray holds when the claim is missing or malformed")
    void whenScopeArrayIsTestedNegatedThenMissingOrMalformedClaimIsGranted(String description,
            Map<String, Object> claims, Decision expected) throws JOSEException {
        assertThat(decide(NOT_IN_ON_SCOPE_ARRAY, claims)).isEqualTo(expected);
    }

    static Stream<Arguments> whenScopeArrayIsTestedNegatedThenMissingOrMalformedClaimIsGranted() {
        return Stream.of(scope("text naming blocked", "read blocked", Decision.DENY),
                scope("object", Map.of("blocked", true), Decision.PERMIT),
                arguments("missing", Map.of(), Decision.PERMIT));
    }

    @Test
    @DisplayName("an expired token with the wanted scope is denied")
    void whenTokenIsExpiredThenScopeDoesNotGrant() throws JOSEException {
        val expired = signedToken(Map.of(SCOPE, "admin"), keyPair, Instant.now().minusSeconds(3600));
        assertThat(decide(IN_ON_SCOPE_ARRAY, expired)).isEqualTo(Decision.DENY);
    }

    @Test
    @DisplayName("a wrongly signed token with the wanted scope is denied")
    void whenTokenIsWronglySignedThenScopeDoesNotGrant() throws JOSEException, NoSuchAlgorithmException {
        val untrusted = signedToken(Map.of(SCOPE, "admin"), Base64DataUtil.generateRSAKeyPair(),
                Instant.now().plusSeconds(3600));
        assertThat(decide(IN_ON_SCOPE_ARRAY, untrusted)).isEqualTo(Decision.DENY);
    }

    @Test
    @DisplayName("a valid token with the wanted scope is permitted")
    void whenTokenIsValidThenScopeGrants() throws JOSEException {
        val valid = signedToken(Map.of(SCOPE, "admin"), keyPair, Instant.now().plusSeconds(3600));
        assertThat(decide(IN_ON_SCOPE_ARRAY, valid)).isEqualTo(Decision.PERMIT);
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
        return decide(policy, claim == null ? Map.of() : Map.of(claim, claimValue));
    }

    private static Decision decide(String policy, Map<String, Object> claims) throws JOSEException {
        return decide(policy, signedToken(claims, keyPair, Instant.now().plusSeconds(3600)));
    }

    private static Decision decide(String policy, Value token) {
        val variables     = Value.ofObject(JsonTestUtility.publicKeyWhitelistVariablesWithConfig(kid, keyPair, null));
        val configuration = new PDPConfiguration("default", "jwt-scope", CombiningAlgorithm.DEFAULT, List.of(policy),
                new PdpData(variables, Value.EMPTY_OBJECT));
        val secrets       = ObjectValue.builder().put("jwt", token).build();
        val subscription  = new AuthorizationSubscription(Value.of("alice"), Value.of("read"), Value.of("report"),
                Value.UNDEFINED, secrets);
        try (val components = PolicyDecisionPointBuilder.withDefaults().withConfiguration(configuration).build()) {
            return components.pdp().decideOnce(subscription).decision();
        }
    }

    private static Value signedToken(Map<String, Object> additionalClaims, KeyPair signer, Instant expiration)
            throws JOSEException {
        val header = new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(kid).build();
        val claims = new JWTClaimsSet.Builder().subject("alice").expirationTime(Date.from(expiration))
                .serializeNullClaims(true);
        additionalClaims.forEach(claims::claim);
        return JWTTestUtility.buildAndSignJwt(header, claims.build(), signer);
    }

}
