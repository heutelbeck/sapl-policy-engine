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

import java.time.Duration;

import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.boot.web.servlet.ServletContextInitializer;
import org.springframework.boot.web.servlet.ServletRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.jwt.JwtDecoder;

import jakarta.servlet.Servlet;

import io.micrometer.core.instrument.MeterRegistry;
import io.sapl.node.NodeApis;
import io.sapl.node.SaplNodeProperties;
import io.sapl.node.auth.UserLookupService;
import io.sapl.node.auth.http.CachingHttpAuthHandler;
import io.sapl.node.auth.http.HttpAuthHandler;
import io.sapl.node.limits.ConcurrencyLimit;
import io.sapl.node.limits.RateLimit;
import io.sapl.node.limits.RejectionReporter;
import io.sapl.node.http.pdp.DecideOnceServlet;
import io.sapl.node.http.pdp.DecideStreamServlet;
import io.sapl.node.http.pdp.MultiDecideAllOnceServlet;
import io.sapl.node.http.pdp.MultiDecideAllServlet;
import io.sapl.node.http.pdp.MultiDecideServlet;
import io.sapl.node.http.pdp.SseConnectionRegistry;
import io.sapl.pdp.MultiplexingBlockingPolicyDecisionPoint;
import io.sapl.node.SubscriptionSecretsUnsealing;
import lombok.val;
import tools.jackson.databind.json.JsonMapper;

/**
 * Wires the bypass-Spring HTTP PDP endpoint. Registers raw servlets for the
 * {@code /api/pdp/*} routes via {@link ServletRegistrationBean} so that
 * Jetty dispatches them directly, skipping Spring MVC's
 * {@code DispatcherServlet}. Spring Security is configured to ignore the
 * same routes. Per-request authentication is handled by
 * {@link HttpAuthHandler} which caches verified credentials.
 */
@Configuration
class PdpHttpEndpointConfiguration {

    private static final String LIMIT_REQUESTS = "unary HTTP requests limited to %d per second";
    private static final String LIMIT_STREAMS  = "concurrent SSE decision streams limited to %d";

    @Bean
    SseExecutors sseExecutors(SaplNodeProperties properties) {
        return new SseExecutors(properties.getHttp().getSse().getKeepAlivePoolSize());
    }

    @Bean
    FilterRegistrationBean<RequestBodySizeLimitFilter> requestBodySizeLimitFilter(SaplNodeProperties properties) {
        // Global cap against oversized POST bodies on the SAPL HTTP surface.
        // 64 KiB default is generous for typical authorization subscriptions
        // (subject + action + resource + small context). Operators with very
        // large multi-decide payloads or rich environment maps can raise it.
        // This cap is HTTP only. The RSocket transport is bounded by its protocol
        // frame ceiling via io.sapl.node.rsocket.max-inbound-payload-size, which
        // cannot be set below 16 MiB.
        val registration = new FilterRegistrationBean<>(
                new RequestBodySizeLimitFilter(properties.getHttp().getMaxRequestBodyBytes()));
        registration.addUrlPatterns(PdpHttpPaths.ALL, "/access/v1/*");
        registration.setName("requestBodySizeLimitFilter");
        return registration;
    }

    @Bean
    ServletContextInitializer sseStreamLimitFilter(SaplNodeProperties properties,
            ObjectProvider<MeterRegistry> meterRegistry) {
        val maxConcurrentStreams = properties.getLimits().getHttp().getSse().getMaxConcurrentStreams();
        // Non-positive means unbounded. The no-op initializer registers no
        // filter, so an unlimited node runs the request path without any
        // admission check. A runtime check instead of @Conditional keeps this correct in
        // GraalVM native images, and the servlet bootstrap collects these beans
        // by type, so returning null is not an option here.
        if (maxConcurrentStreams <= 0) {
            return servletContext -> {};
        }
        val reporter     = new RejectionReporter("http-sse-streams", LIMIT_STREAMS.formatted(maxConcurrentStreams),
                meterRegistry.getIfAvailable());
        val registration = new FilterRegistrationBean<>(
                new SseStreamLimitFilter(new ConcurrencyLimit(maxConcurrentStreams), reporter));
        registration.addUrlPatterns(PdpHttpPaths.DECIDE, PdpHttpPaths.MULTI_DECIDE, PdpHttpPaths.MULTI_DECIDE_ALL);
        registration.setName("sseStreamLimitFilter");
        return registration;
    }

    @Bean
    ServletContextInitializer requestRateLimitFilter(SaplNodeProperties properties,
            ObjectProvider<MeterRegistry> meterRegistry) {
        val requestsPerSecond = properties.getLimits().getHttp().getRequestsPerSecond();
        // Non-positive means unbounded, same no-op pattern as the SSE cap.
        if (requestsPerSecond <= 0) {
            return servletContext -> {};
        }
        val reporter     = new RejectionReporter("http-requests", LIMIT_REQUESTS.formatted(requestsPerSecond),
                meterRegistry.getIfAvailable());
        val registration = new FilterRegistrationBean<>(
                new RequestRateLimitFilter(new RateLimit(requestsPerSecond), reporter));
        registration.addUrlPatterns(PdpHttpPaths.DECIDE_ONCE, PdpHttpPaths.MULTI_DECIDE_ALL_ONCE);
        registration.setName("requestRateLimitFilter");
        return registration;
    }

    @Bean
    HttpAuthHandler httpAuthHandler(SaplNodeProperties properties, UserLookupService userLookupService,
            @Nullable JwtDecoder jwtDecoder) {
        val cache = properties.getHttp().getAuthCache();
        return new CachingHttpAuthHandler(properties, userLookupService, jwtDecoder, cache.getPositiveTtl(),
                cache.getNegativeTtl(), cache.getMaxSize());
    }

    @Bean
    ServletRegistrationBean<DecideOnceServlet> decideOnceServletRegistration(
            MultiplexingBlockingPolicyDecisionPoint pdp, HttpAuthHandler authHandler, JsonMapper mapper,
            SubscriptionSecretsUnsealing secretsUnsealing, NodeApis apis) {
        return register(new DecideOnceServlet(pdp, authHandler, mapper, secretsUnsealing), PdpHttpPaths.DECIDE_ONCE,
                "saplDecideOnceServlet", false, apis);
    }

    @Bean
    ServletRegistrationBean<MultiDecideAllOnceServlet> multiDecideAllOnceServletRegistration(
            MultiplexingBlockingPolicyDecisionPoint pdp, HttpAuthHandler authHandler, JsonMapper mapper,
            SubscriptionSecretsUnsealing secretsUnsealing, SaplNodeProperties properties, NodeApis apis) {
        return register(
                new MultiDecideAllOnceServlet(pdp, authHandler, mapper, secretsUnsealing,
                        properties.getMaxMultiSubscriptionCount()),
                PdpHttpPaths.MULTI_DECIDE_ALL_ONCE, "saplMultiDecideAllOnceServlet", false, apis);
    }

    @Bean
    ServletRegistrationBean<DecideStreamServlet> decideStreamServletRegistration(
            MultiplexingBlockingPolicyDecisionPoint pdp, HttpAuthHandler authHandler, JsonMapper mapper,
            SubscriptionSecretsUnsealing secretsUnsealing, SseExecutors sseExecutors,
            SseConnectionRegistry sseConnectionRegistry, SaplNodeProperties properties, NodeApis apis) {
        return register(
                new DecideStreamServlet(pdp, authHandler, mapper, secretsUnsealing, keepAlive(properties),
                        sseExecutors.keepAliveScheduler(), sseExecutors.streamPumpExecutor(), sseConnectionRegistry),
                PdpHttpPaths.DECIDE, "saplDecideStreamServlet", true, apis);
    }

    @Bean
    ServletRegistrationBean<MultiDecideServlet> multiDecideServletRegistration(
            MultiplexingBlockingPolicyDecisionPoint pdp, HttpAuthHandler authHandler, JsonMapper mapper,
            SubscriptionSecretsUnsealing secretsUnsealing, SseExecutors sseExecutors,
            SseConnectionRegistry sseConnectionRegistry, SaplNodeProperties properties, NodeApis apis) {
        return register(
                new MultiDecideServlet(pdp, authHandler, mapper, secretsUnsealing, keepAlive(properties),
                        sseExecutors.keepAliveScheduler(), sseExecutors.streamPumpExecutor(), sseConnectionRegistry,
                        properties.getMaxMultiSubscriptionCount()),
                PdpHttpPaths.MULTI_DECIDE, "saplMultiDecideServlet", true, apis);
    }

    @Bean
    ServletRegistrationBean<MultiDecideAllServlet> multiDecideAllServletRegistration(
            MultiplexingBlockingPolicyDecisionPoint pdp, HttpAuthHandler authHandler, JsonMapper mapper,
            SubscriptionSecretsUnsealing secretsUnsealing, SseExecutors sseExecutors,
            SseConnectionRegistry sseConnectionRegistry, SaplNodeProperties properties, NodeApis apis) {
        return register(
                new MultiDecideAllServlet(pdp, authHandler, mapper, secretsUnsealing, keepAlive(properties),
                        sseExecutors.keepAliveScheduler(), sseExecutors.streamPumpExecutor(), sseConnectionRegistry,
                        properties.getMaxMultiSubscriptionCount()),
                PdpHttpPaths.MULTI_DECIDE_ALL, "saplMultiDecideAllServlet", true, apis);
    }

    private static Duration keepAlive(SaplNodeProperties properties) {
        return Duration.ofSeconds(properties.getKeepAlive());
    }

    /** Registers a servlet of the SAPL HTTP API, unless the PDP API is off. */
    private static <T extends Servlet> ServletRegistrationBean<T> register(T servlet, String urlPattern,
            String beanName, boolean asyncSupported, NodeApis apis) {
        val registration = new ServletRegistrationBean<>(servlet, urlPattern);
        registration.setName(beanName);
        registration.setLoadOnStartup(1);
        if (asyncSupported) {
            registration.setAsyncSupported(true);
        }
        registration.setEnabled(apis.pdp());
        return registration;
    }
}
