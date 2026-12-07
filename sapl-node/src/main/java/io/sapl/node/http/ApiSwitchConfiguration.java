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
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;

import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.boot.web.servlet.ServletContextInitializer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import io.sapl.api.SaplVersion;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpFilter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.val;

/**
 * Switches the APIs of the node on and off at runtime. The PDP API answers
 * authorization subscriptions over the SAPL HTTP API, the OpenID Authorization
 * API and RSocket. The Attribute API changes and reads the attribute values of
 * the attribute repository. The OpenID Authorization API can be switched off
 * on its own. Loading the configuration of the PDPs runs in any case.
 * <p>
 * A disabled API answers {@code 404} and is left out of the OpenAPI document.
 * The switches are checked at runtime instead of with {@code @Conditional}, so
 * they also work in a native image, whose conditions are fixed when it is
 * built.
 */
@Configuration(proxyBeanMethods = false)
class ApiSwitchConfiguration {

    static final String ATTRIBUTE_API_ENABLED    = "${io.sapl.attribute-api.enabled:true}";
    static final String OPENID_AUTHZ_API_ENABLED = "${io.sapl.node.openid-authz-api.enabled:true}";
    static final String PDP_API_ENABLED          = "${io.sapl.node.pdp-api.enabled:true}";

    static final String ATTRIBUTE_API_PATH    = "/api/attributes/*";
    static final String OPENID_AUTHZ_API_PATH = "/access/v1/*";
    static final String SAPL_HTTP_API_PATH    = "/api/pdp/*";

    @Bean
    ServletContextInitializer disabledApiFilter(@Value(PDP_API_ENABLED) boolean pdpApiEnabled,
            @Value(OPENID_AUTHZ_API_ENABLED) boolean openIdAuthzApiEnabled,
            @Value(ATTRIBUTE_API_ENABLED) boolean attributeApiEnabled) {
        val disabledPaths = disabledPaths(pdpApiEnabled, openIdAuthzApiEnabled, attributeApiEnabled);
        if (disabledPaths.isEmpty()) {
            return servletContext -> {};
        }
        val registration = new FilterRegistrationBean<>(new DisabledApiFilter());
        registration.setUrlPatterns(disabledPaths);
        registration.setName("disabledApiFilter");
        return registration;
    }

    /**
     * Removes the paths springdoc found on controllers of a disabled API. The
     * paths of the PDP HTTP API come from a static document that is merged in
     * only while the PDP API is on.
     */
    @Bean
    OpenApiCustomizer disabledApiDocumentation(@Value(PDP_API_ENABLED) boolean pdpApiEnabled,
            @Value(OPENID_AUTHZ_API_ENABLED) boolean openIdAuthzApiEnabled,
            @Value(ATTRIBUTE_API_ENABLED) boolean attributeApiEnabled) {
        val prefixes = disabledPaths(pdpApiEnabled, openIdAuthzApiEnabled, attributeApiEnabled).stream()
                .map(pattern -> pattern.substring(0, pattern.length() - 2)).toList();
        return openApi -> removePaths(openApi, prefixes);
    }

    static List<String> disabledPaths(boolean pdpApiEnabled, boolean openIdAuthzApiEnabled,
            boolean attributeApiEnabled) {
        val paths = new ArrayList<String>();
        if (!pdpApiEnabled) {
            paths.add(SAPL_HTTP_API_PATH);
        }
        if (!pdpApiEnabled || !openIdAuthzApiEnabled) {
            paths.add(OPENID_AUTHZ_API_PATH);
        }
        if (!attributeApiEnabled) {
            paths.add(ATTRIBUTE_API_PATH);
        }
        return paths;
    }

    /** Removes the paths under the prefixes and the tags no operation uses anymore. */
    private static void removePaths(OpenAPI openApi, List<String> prefixes) {
        if (prefixes.isEmpty() || openApi.getPaths() == null) {
            return;
        }
        openApi.getPaths().keySet().removeIf(
                path -> prefixes.stream().anyMatch(prefix -> path.equals(prefix) || path.startsWith(prefix + "/")));
        if (openApi.getTags() == null) {
            return;
        }
        val usedTags = new HashSet<String>();
        openApi.getPaths().values().forEach(item -> item.readOperations().stream().map(Operation::getTags)
                .filter(Objects::nonNull).forEach(usedTags::addAll));
        openApi.getTags().removeIf(tag -> !usedTags.contains(tag.getName()));
    }

    /** Answers every request with {@code 404}, as if the API did not exist. */
    static final class DisabledApiFilter extends HttpFilter {

        @Serial
        private static final long serialVersionUID = SaplVersion.VERSION_UID;

        @Override
        protected void doFilter(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                throws IOException {
            response.sendError(HttpServletResponse.SC_NOT_FOUND);
        }
    }
}
