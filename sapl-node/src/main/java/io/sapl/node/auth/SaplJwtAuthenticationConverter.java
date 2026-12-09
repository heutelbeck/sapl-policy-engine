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

import static io.sapl.node.auth.JwtClaimPaths.resolveStringClaim;

import static io.sapl.node.auth.SaplRoles.PDP_CLIENT_AUTHORITIES;

import org.jspecify.annotations.NonNull;
import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;

import io.sapl.node.SaplNodeProperties;
import lombok.RequiredArgsConstructor;
import lombok.val;

/**
 * Converts a JWT to a {@link SaplJwtAuthenticationToken}, extracting the
 * pdpId from claims.
 */
@RequiredArgsConstructor
public class SaplJwtAuthenticationConverter implements Converter<Jwt, AbstractAuthenticationToken> {

    static final String ERROR_MISSING_EXPIRY       = "JWT token missing required claim: exp.";
    static final String ERROR_MISSING_PDP_ID_CLAIM = "JWT token missing required claim: %s.";

    private final SaplNodeProperties properties;

    @Override
    public @NonNull AbstractAuthenticationToken convert(@NonNull Jwt jwt) {
        val pdpIdClaim = properties.getOauth().getPdpIdClaim();
        val pdpIdValue = resolveStringClaim(jwt, pdpIdClaim);
        if (pdpIdValue == null || pdpIdValue.isBlank()) {
            if (properties.isRejectOnMissingPdpId()) {
                throw missingPdpIdClaim(pdpIdClaim);
            }
            return new SaplJwtAuthenticationToken(jwt, PDP_CLIENT_AUTHORITIES, properties.getDefaultPdpId());
        }
        return new SaplJwtAuthenticationToken(jwt, PDP_CLIENT_AUTHORITIES, pdpIdValue);
    }

    /**
     * The refusal of a token without the claim of the PDP id. The challenge
     * of the refusal says {@code invalid_token} and names the missing claim.
     *
     * @param pdpIdClaim the claim of the PDP id
     * @return the refusal
     */
    public static InvalidBearerTokenException missingPdpIdClaim(String pdpIdClaim) {
        return new InvalidBearerTokenException(ERROR_MISSING_PDP_ID_CLAIM.formatted(pdpIdClaim));
    }

    /**
     * The refusal of a token without an expiry. The challenge of the refusal
     * says {@code invalid_token} and names the missing claim.
     *
     * @return the refusal
     */
    public static InvalidBearerTokenException missingExpiry() {
        return new InvalidBearerTokenException(ERROR_MISSING_EXPIRY);
    }
}
