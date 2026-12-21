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
package io.sapl.node.cli.support;

import io.sapl.api.pdp.AuthorizationSubscription;
import io.sapl.node.cli.options.NamedSubscriptionOptions;
import io.sapl.node.cli.options.SubscriptionInputOptions;
import lombok.experimental.UtilityClass;
import lombok.val;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Reads the authorization subscription of a CLI command from its options, a
 * file or standard input.
 */
@UtilityClass
public class SubscriptionResolver {

    private static final Path STDIN_MARKER = Path.of("-");

    static final String ERROR_READING_STDIN               = "Error: Failed to read subscription from stdin: %s";
    static final String ERROR_READING_SUBSCRIPTION_FILE   = "Error: Failed to read subscription file: %s";
    static final String ERROR_SUBSCRIPTION_FILE_NOT_FOUND = "Error: Subscription file not found: %s.";
    static final String ERROR_SUBSCRIPTION_INVALID_JSON   = "Error: Invalid JSON in subscription: %s";
    static final String ERROR_SUBSCRIPTION_NULL           = "Error: The subscription is null. Provide a JSON object with subject, action and resource.";
    static final String ERROR_SUBSCRIPTION_REQUIRED       = "Error: No subscription provided. Use -s/-a/-r flags or -f <file> (-f - for stdin).";

    /**
     * @param subscriptionInput the subscription options, or null if none were
     * given
     * @param mapper the mapper for JSON of subscriptions
     * @return the subscription
     * @throws IllegalArgumentException if no subscription was given or it cannot
     * be read
     */
    public static AuthorizationSubscription resolve(@Nullable SubscriptionInputOptions subscriptionInput,
            JsonMapper mapper) {
        if (subscriptionInput != null) {
            return buildSubscription(subscriptionInput, mapper);
        }
        throw new IllegalArgumentException(ERROR_SUBSCRIPTION_REQUIRED);
    }

    private static AuthorizationSubscription buildSubscription(SubscriptionInputOptions subscriptionInput,
            JsonMapper mapper) {
        if (subscriptionInput.named != null) {
            return buildNamedSubscription(subscriptionInput.named, mapper);
        }
        return buildFileSubscription(subscriptionInput.file, mapper);
    }

    private static AuthorizationSubscription buildNamedSubscription(NamedSubscriptionOptions named, JsonMapper mapper) {
        return AuthorizationSubscription.of(named.subject, named.action, named.resource, named.environment,
                named.secrets, mapper);
    }

    private static AuthorizationSubscription buildFileSubscription(Path file, JsonMapper mapper) {
        if (STDIN_MARKER.equals(file)) {
            return readSubscriptionFromStdin(mapper);
        }
        if (!Files.isRegularFile(file)) {
            throw new IllegalArgumentException(ERROR_SUBSCRIPTION_FILE_NOT_FOUND.formatted(file));
        }
        try {
            val content = Files.readString(file);
            return deserializeSubscription(mapper, content);
        } catch (IOException e) {
            throw new IllegalArgumentException(ERROR_READING_SUBSCRIPTION_FILE.formatted(e.getMessage()), e);
        }
    }

    private static AuthorizationSubscription readSubscriptionFromStdin(JsonMapper mapper) {
        try {
            val content = new String(System.in.readAllBytes(), StandardCharsets.UTF_8).trim();
            return deserializeSubscription(mapper, content);
        } catch (IOException e) {
            throw new IllegalArgumentException(ERROR_READING_STDIN.formatted(e.getMessage()), e);
        }
    }

    private static AuthorizationSubscription deserializeSubscription(JsonMapper mapper, String json) {
        try {
            val subscription = mapper.readValue(json, AuthorizationSubscription.class);
            if (subscription == null) {
                throw new IllegalArgumentException(ERROR_SUBSCRIPTION_NULL);
            }
            return subscription;
        } catch (JacksonException e) {
            throw new IllegalArgumentException(ERROR_SUBSCRIPTION_INVALID_JSON.formatted(e.getMessage()), e);
        }
    }

}
