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
package io.sapl.node.auth.http;

import java.io.Serial;

import io.sapl.api.SaplVersion;

/**
 * Thrown by {@link HttpAuthHandler} when authentication is required and fails
 * (or when no credentials are supplied while at least one authentication
 * mechanism is mandatory). The bypass-Spring servlets translate this into an
 * HTTP 401 response.
 */
public class HttpAuthenticationException extends RuntimeException {

    @Serial
    private static final long serialVersionUID = SaplVersion.VERSION_UID;

    public static final String ERROR_AUTHENTICATION_FAILED = "Authentication failed.";

    /**
     * @param message why the authentication failed
     */
    public HttpAuthenticationException(String message) {
        super(message);
    }

    /**
     * @param message why the authentication failed
     * @param cause the failure that made the authentication fail
     */
    public HttpAuthenticationException(String message, Throwable cause) {
        super(message, cause);
    }
}
