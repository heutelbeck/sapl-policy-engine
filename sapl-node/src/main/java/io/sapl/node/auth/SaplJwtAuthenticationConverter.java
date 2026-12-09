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

    static final String ERROR_MISSING_PDP_ID_CLAIM = "JWT token missing required claim: %s.";

    private final SaplNodeProperties properties;

    @Override
    public @NonNull AbstractAuthenticationToken convert(@NonNull Jwt jwt) {
        return new SaplJwtAuthenticationToken(jwt, PDP_CLIENT_AUTHORITIES, pdpIdOf(jwt, properties));
    }

    /**
     * The PDP id a token of a client stands for. Every API of the node that
     * accepts a JWT takes the PDP id from here.
     *
     * @param jwt the token, already verified by the decoder of the node
     * @param properties the settings of the node
     * @return the PDP id of the claim of the PDP id, or the default PDP id if
     * the token has no such claim and the node accepts that
     * @throws InvalidBearerTokenException if the token has no such claim and
     * the node rejects tokens without it. The challenge of the refusal says
     * {@code invalid_token} and names the missing claim.
     */
    public static String pdpIdOf(Jwt jwt, SaplNodeProperties properties) {
        val pdpIdClaim = properties.getOauth().getPdpIdClaim();
        val pdpId      = resolveStringClaim(jwt, pdpIdClaim);
        if (pdpId != null && !pdpId.isBlank()) {
            return pdpId;
        }
        if (properties.isRejectOnMissingPdpId()) {
            throw new InvalidBearerTokenException(ERROR_MISSING_PDP_ID_CLAIM.formatted(pdpIdClaim));
        }
        return properties.getDefaultPdpId();
    }
}
