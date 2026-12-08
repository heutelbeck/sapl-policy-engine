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
package io.sapl.node.http;

import java.io.IOException;
import java.io.Serial;

import org.jspecify.annotations.Nullable;

import io.sapl.api.SaplVersion;
import lombok.experimental.StandardException;

/**
 * Signals that a request body exceeded the configured size limit while it was
 * being read. Extending {@link IOException} lets it surface through the
 * standard stream-read contract: the bypass-Spring PDP servlets read the body
 * inside {@code catch (IOException | ...)} blocks and can therefore translate
 * this into an HTTP {@code 413 Content Too Large} response, rather than letting
 * a Spring MVC {@code ResponseStatusException} escape unhandled to the
 * container and surface as a generic {@code 500}.
 */
@StandardException
public final class RequestBodyTooLargeException extends IOException {

    @Serial
    private static final long serialVersionUID = SaplVersion.VERSION_UID;

    /**
     * Reports whether the given throwable was caused by a request-body overflow.
     * Jackson may wrap the {@link RequestBodyTooLargeException} thrown by the
     * input stream into its own exception, so the whole cause chain is scanned.
     *
     * @param throwable the throwable to inspect, may be null
     * @return true if a {@link RequestBodyTooLargeException} appears in the cause
     * chain
     */
    public static boolean isCausedBy(@Nullable Throwable throwable) {
        return causeOf(throwable) != null;
    }

    /**
     * Finds the request-body overflow in the cause chain of the given
     * throwable. Jackson and Spring MVC may wrap it into their own exceptions.
     *
     * @param throwable the throwable to inspect, may be null
     * @return the {@link RequestBodyTooLargeException} of the cause chain, or
     * {@code null} if there is none
     */
    public static @Nullable RequestBodyTooLargeException causeOf(@Nullable Throwable throwable) {
        for (var current = throwable; current != null; current = current.getCause()) {
            if (current instanceof RequestBodyTooLargeException tooLarge) {
                return tooLarge;
            }
        }
        return null;
    }
}
