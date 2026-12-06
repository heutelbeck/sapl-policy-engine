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
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.boot.web.servlet.ServletContextInitializer;
import org.springframework.boot.web.servlet.ServletRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.jwt.JwtDecoder;

import jakarta.servlet.Servlet;

import io.micrometer.core.instrument.MeterRegistry;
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
    SseExecutors sseExecutors(@Value("${io.sapl.node.http.sse.keep-alive-pool-size:0}") int keepAlivePoolSize) {
        return new SseExecutors(keepAlivePoolSize);
    }

    @Bean
    FilterRegistrationBean<RequestBodySizeLimitFilter> requestBodySizeLimitFilter(
            @Value("${io.sapl.node.http.max-request-body-bytes:65536}") long maxRequestBodyBytes) {
        // Global cap against oversized POST bodies on the SAPL HTTP surface.
        // 64 KiB default is generous for typical authorization subscriptions
        // (subject + action + resource + small context). Operators with very
        // large multi-decide payloads or rich environment maps can raise it.
        // This cap is HTTP only. The RSocket transport is bounded by its protocol
        // frame ceiling via sapl.pdp.rsocket.max-inbound-payload-size, which cannot
        // be set below 16 MiB.
        val registration = new FilterRegistrationBean<>(new RequestBodySizeLimitFilter(maxRequestBodyBytes));
        registration.addUrlPatterns("/api/pdp/*", "/access/v1/*");
        registration.setName("requestBodySizeLimitFilter");
        return registration;
    }

    @Bean
    ServletContextInitializer sseStreamLimitFilter(
            @Value("${io.sapl.node.limits.http.sse.max-concurrent-streams:0}") int maxConcurrentStreams,
            ObjectProvider<MeterRegistry> meterRegistry) {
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
        registration.addUrlPatterns("/api/pdp/decide", "/api/pdp/multi-decide", "/api/pdp/multi-decide-all");
        registration.setName("sseStreamLimitFilter");
        return registration;
    }

    @Bean
    ServletContextInitializer requestRateLimitFilter(
            @Value("${io.sapl.node.limits.http.requests-per-second:0}") int requestsPerSecond,
            ObjectProvider<MeterRegistry> meterRegistry) {
        // Non-positive means unbounded, same no-op pattern as the SSE cap.
        if (requestsPerSecond <= 0) {
            return servletContext -> {};
        }
        val reporter     = new RejectionReporter("http-requests", LIMIT_REQUESTS.formatted(requestsPerSecond),
                meterRegistry.getIfAvailable());
        val registration = new FilterRegistrationBean<>(
                new RequestRateLimitFilter(new RateLimit(requestsPerSecond), reporter));
        registration.addUrlPatterns("/api/pdp/decide-once", "/api/pdp/multi-decide-all-once");
        registration.setName("requestRateLimitFilter");
        return registration;
    }

    @Bean
    HttpAuthHandler httpAuthHandler(SaplNodeProperties properties, UserLookupService userLookupService,
            @Nullable JwtDecoder jwtDecoder,
            @Value("${io.sapl.node.http.auth-cache.positive-ttl:5m}") Duration positiveTtl,
            @Value("${io.sapl.node.http.auth-cache.negative-ttl:5s}") Duration negativeTtl,
            @Value("${io.sapl.node.http.auth-cache.max-size:10000}") long maxSize) {
        return new CachingHttpAuthHandler(properties, userLookupService, jwtDecoder, positiveTtl, negativeTtl, maxSize);
    }

    @Bean
    ServletRegistrationBean<DecideOnceServlet> decideOnceServletRegistration(
            MultiplexingBlockingPolicyDecisionPoint pdp, HttpAuthHandler authHandler, JsonMapper mapper,
            SubscriptionSecretsUnsealing secretsUnsealing) {
        return register(new DecideOnceServlet(pdp, authHandler, mapper, secretsUnsealing), "/api/pdp/decide-once",
                "saplDecideOnceServlet", false);
    }

    @Bean
    ServletRegistrationBean<MultiDecideAllOnceServlet> multiDecideAllOnceServletRegistration(
            MultiplexingBlockingPolicyDecisionPoint pdp, HttpAuthHandler authHandler, JsonMapper mapper,
            SubscriptionSecretsUnsealing secretsUnsealing,
            @Value("${io.sapl.node.max-multi-subscription-count:256}") int maxMultiSubscriptionCount) {
        return register(
                new MultiDecideAllOnceServlet(pdp, authHandler, mapper, secretsUnsealing, maxMultiSubscriptionCount),
                "/api/pdp/multi-decide-all-once", "saplMultiDecideAllOnceServlet", false);
    }

    @Bean
    ServletRegistrationBean<DecideStreamServlet> decideStreamServletRegistration(
            MultiplexingBlockingPolicyDecisionPoint pdp, HttpAuthHandler authHandler, JsonMapper mapper,
            SubscriptionSecretsUnsealing secretsUnsealing, SseExecutors sseExecutors,
            SseConnectionRegistry sseConnectionRegistry,
            @Value("${io.sapl.node.keep-alive:15}") long keepAliveSeconds) {
        return register(
                new DecideStreamServlet(pdp, authHandler, mapper, secretsUnsealing,
                        Duration.ofSeconds(keepAliveSeconds), sseExecutors.keepAliveScheduler(),
                        sseExecutors.streamPumpExecutor(), sseConnectionRegistry),
                "/api/pdp/decide", "saplDecideStreamServlet", true);
    }

    @Bean
    ServletRegistrationBean<MultiDecideServlet> multiDecideServletRegistration(
            MultiplexingBlockingPolicyDecisionPoint pdp, HttpAuthHandler authHandler, JsonMapper mapper,
            SubscriptionSecretsUnsealing secretsUnsealing, SseExecutors sseExecutors,
            SseConnectionRegistry sseConnectionRegistry, @Value("${io.sapl.node.keep-alive:15}") long keepAliveSeconds,
            @Value("${io.sapl.node.max-multi-subscription-count:256}") int maxMultiSubscriptionCount) {
        return register(new MultiDecideServlet(pdp, authHandler, mapper, secretsUnsealing,
                Duration.ofSeconds(keepAliveSeconds), sseExecutors.keepAliveScheduler(),
                sseExecutors.streamPumpExecutor(), sseConnectionRegistry, maxMultiSubscriptionCount),
                "/api/pdp/multi-decide", "saplMultiDecideServlet", true);
    }

    @Bean
    ServletRegistrationBean<MultiDecideAllServlet> multiDecideAllServletRegistration(
            MultiplexingBlockingPolicyDecisionPoint pdp, HttpAuthHandler authHandler, JsonMapper mapper,
            SubscriptionSecretsUnsealing secretsUnsealing, SseExecutors sseExecutors,
            SseConnectionRegistry sseConnectionRegistry, @Value("${io.sapl.node.keep-alive:15}") long keepAliveSeconds,
            @Value("${io.sapl.node.max-multi-subscription-count:256}") int maxMultiSubscriptionCount) {
        return register(
                new MultiDecideAllServlet(pdp, authHandler, mapper, secretsUnsealing,
                        Duration.ofSeconds(keepAliveSeconds), sseExecutors.keepAliveScheduler(),
                        sseExecutors.streamPumpExecutor(), sseConnectionRegistry, maxMultiSubscriptionCount),
                "/api/pdp/multi-decide-all", "saplMultiDecideAllServlet", true);
    }

    private static <T extends Servlet> ServletRegistrationBean<T> register(T servlet, String urlPattern,
            String beanName, boolean asyncSupported) {
        val registration = new ServletRegistrationBean<>(servlet, urlPattern);
        registration.setName(beanName);
        registration.setLoadOnStartup(1);
        if (asyncSupported) {
            registration.setAsyncSupported(true);
        }
        return registration;
    }
}
