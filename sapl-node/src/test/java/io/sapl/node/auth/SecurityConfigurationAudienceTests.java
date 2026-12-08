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
package io.sapl.node.auth;

import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.security.oauth2.jwt.Jwt;

import java.time.Instant;
import java.util.List;
import java.util.stream.Stream;

import static io.sapl.node.auth.SecurityConfiguration.jwtValidator;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@DisplayName("SecurityConfiguration JWT validation")
class SecurityConfigurationAudienceTests {

    private static final String       ISSUER  = "https://idp.example.org/realms/sapl";
    private static final List<String> ALLOWED = List.of("sapl-pdp");

    private static Jwt jwtWithAudience(List<String> audience) {
        val now     = Instant.now();
        var builder = Jwt.withTokenValue("token").header("alg", "RS256").subject("user").issuer(ISSUER).issuedAt(now)
                .expiresAt(now.plusSeconds(300));
        if (audience != null) {
            builder = builder.audience(audience);
        }
        return builder.build();
    }

    private static Jwt jwtWithoutExpiry() {
        return Jwt.withTokenValue("token").header("alg", "RS256").subject("user").issuer(ISSUER).issuedAt(Instant.now())
                .audience(ALLOWED).build();
    }

    @MethodSource("audiences")
    @ParameterizedTest(name = "{0}")
    @DisplayName("the audience of a token is checked against the allowlist")
    void whenTokenIsValidatedThenAudienceIsCheckedAgainstAllowlist(String description, List<String> allowlist,
            List<String> audience, boolean rejected) {
        val validator = jwtValidator(ISSUER, allowlist, List.of(), false);

        val result = validator.validate(jwtWithAudience(audience));

        assertThat(result.hasErrors()).isEqualTo(rejected);
    }

    static Stream<Arguments> audiences() {
        return Stream.of(
                arguments("a token whose audience is in the allowlist is accepted", ALLOWED, List.of("sapl-pdp"),
                        false),
                arguments("a token minted for a different resource server (foreign audience) is rejected", ALLOWED,
                        List.of("other-api"), true),
                arguments("a token without an audience claim is rejected when an allowlist is configured", ALLOWED,
                        null, true),
                arguments("with an empty allowlist the audience is not checked, preserving the default validation",
                        List.of(), List.of("other-api"), false));
    }

    @ValueSource(booleans = { false, true })
    @ParameterizedTest(name = "allow-jwt-without-expiry: {0}")
    @DisplayName("a token without an expiry is accepted only when explicitly allowed")
    void whenJwtHasNoExpiryThenNodeValidatorAcceptsTokenOnlyWithInsecureOptIn(boolean allowJwtWithoutExpiry) {
        val validator = jwtValidator(ISSUER, ALLOWED, List.of(), allowJwtWithoutExpiry);

        val result = validator.validate(jwtWithoutExpiry());

        assertThat(result.hasErrors()).isEqualTo(!allowJwtWithoutExpiry);
    }
}
