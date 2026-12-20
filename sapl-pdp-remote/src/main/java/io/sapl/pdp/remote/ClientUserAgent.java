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
package io.sapl.pdp.remote;

import static io.netty.handler.codec.http.HttpHeaderNames.USER_AGENT;
import static org.springframework.core.io.support.PropertiesLoaderUtils.loadProperties;

import java.io.IOException;

import org.springframework.core.io.ClassPathResource;

import io.netty.handler.codec.http.HttpHeaders;
import lombok.experimental.UtilityClass;
import lombok.val;

@UtilityClass
class ClientUserAgent {

    private static final String VALUE = "sapl-pdp-client-java/" + version();

    static String value() {
        return VALUE;
    }

    static void setIfAbsent(HttpHeaders headers) {
        if (!headers.contains(USER_AGENT)) {
            headers.set(USER_AGENT, VALUE);
        }
    }

    private static String version() {
        val resource = new ClassPathResource("/META-INF/sapl-pdp-remote-version.properties", ClientUserAgent.class);
        try {
            return loadProperties(resource).getProperty("saplVersion", "unknown");
        } catch (IOException e) {
            // A missing build resource must not prevent a decision request.
            return "unknown";
        }
    }
}
