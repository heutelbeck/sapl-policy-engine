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
package io.sapl.attributeapi.auth.apikey;

import io.sapl.attributeapi.auth.AttributeApiUserDetails;
import lombok.val;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import java.security.NoSuchAlgorithmException;
import java.util.Optional;

/**
 * Authenticates the API keys that the {@link ApiKeyAuthenticationFilter}
 * extracts from an {@code Authorization: Bearer sapl_...} header. A valid key
 * yields an authenticated token with the user's pdp id.
 */
public class ApiKeyAuthenticationProvider implements AuthenticationProvider {
    static final String                       ERROR_HASH_ALGORITHM_MISSING = "The hash algorithm for API keys is not available: %s";
    static final String                       ERROR_NO_API_KEY             = "Invalid API key.";
    private final ApiKeyAuthenticationService service;

    /**
     * Creates the authentication provider for api key usage within the Attribute
     * API server.
     *
     * @param service The corresponding api key authentication service.
     */
    public ApiKeyAuthenticationProvider(ApiKeyAuthenticationService service) {
        this.service = service;
    }

    @Override
    public Authentication authenticate(Authentication authentication) throws AuthenticationException {
        val credentials = authentication.getCredentials();

        // Throw a BadCredentialsException instead of a NPE to filter it properly and
        // respond with a 401.
        if (credentials == null) {
            throw new BadCredentialsException(ERROR_NO_API_KEY);
        }

        val key = credentials.toString();

        try {
            val user = service.findByApiKey(key);

            if (user.isPresent()) {
                val details = user.get();
                return UsernamePasswordAuthenticationToken.authenticated(details, null, details.getAuthorities());
            } else {
                throw new BadCredentialsException(ERROR_NO_API_KEY);
            }
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(ERROR_HASH_ALGORITHM_MISSING.formatted(e.getMessage()), e);
        }
    }

    @Override
    public boolean supports(Class<?> authentication) {
        return UsernamePasswordAuthenticationToken.class.isAssignableFrom(authentication);
    }
}
