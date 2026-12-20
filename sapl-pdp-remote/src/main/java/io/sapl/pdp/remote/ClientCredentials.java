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

import static io.sapl.pdp.remote.ClientUserAgent.value;
import static io.sapl.pdp.remote.SuccessfulResponse.requireSuccess;
import static java.net.URI.create;
import static java.time.Instant.now;
import static org.springframework.security.core.authority.AuthorityUtils.createAuthorityList;
import static org.springframework.security.oauth2.client.OAuth2AuthorizeRequest.withClientRegistrationId;
import static org.springframework.web.reactive.function.client.WebClient.builder;
import static reactor.core.publisher.Mono.defer;
import static reactor.core.publisher.Mono.error;

import java.net.URI;
import java.util.concurrent.atomic.AtomicBoolean;

import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.oauth2.client.AuthorizedClientServiceReactiveOAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.ClientCredentialsReactiveOAuth2AuthorizedClientProvider;
import org.springframework.security.oauth2.client.InMemoryReactiveOAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.endpoint.WebClientReactiveClientCredentialsTokenResponseClient;
import org.springframework.security.oauth2.client.registration.InMemoryReactiveClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.ReactiveClientRegistrationRepository;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.web.reactive.function.client.WebClientResponseException;

import lombok.extern.slf4j.Slf4j;
import lombok.val;
import reactor.core.publisher.Mono;

@Slf4j
final class ClientCredentials {
    static final String ERROR_INSECURE_ENDPOINT    = "The token endpoint requires TLS unless insecure transport is explicitly allowed.";
    static final String ERROR_INVALID_ENDPOINT     = "The token endpoint must be an absolute HTTP or HTTPS URL without user information.";
    static final String ERROR_NO_AUTHORIZED_CLIENT = "The client could not obtain a bearer token.";
    static final String WARN_INSECURE_ENDPOINT     = "The token endpoint uses an unencrypted connection.";

    private final AtomicBoolean warned = new AtomicBoolean();
    private final boolean       allowInsecure;

    private ClientCredentials(boolean allowInsecure) {
        this.allowInsecure = allowInsecure;
    }

    static Mono<String> tokens(ReactiveClientRegistrationRepository registrations, String id, String principalName,
            boolean allowInsecure) {
        val policy = new ClientCredentials(allowInsecure);
        if (registrations instanceof InMemoryReactiveClientRegistrationRepository local) {
            for (val registration : local) {
                if (id.equals(registration.getRegistrationId())) {
                    policy.validate(create(registration.getProviderDetails().getTokenUri()));
                }
            }
        }
        // Dynamic registrations are checked on every grant without blocking the builder.
        val grants    = builder().filter((request, next) -> {
                          policy.validate(request.url());
                          return next.exchange(request);
                      }).filter(requireSuccess()).defaultHeader(HttpHeaders.USER_AGENT, value()).build();
        val responses = new WebClientReactiveClientCredentialsTokenResponseClient();
        responses.setWebClient(grants);
        val provider = new ClientCredentialsReactiveOAuth2AuthorizedClientProvider();
        provider.setAccessTokenResponseClient(responses);
        val service = new InMemoryReactiveOAuth2AuthorizedClientService(registrations);
        val manager = new AuthorizedClientServiceReactiveOAuth2AuthorizedClientManager(registrations, service);
        manager.setAuthorizedClientProvider(provider);
        val principal     = new AnonymousAuthenticationToken(principalName, principalName,
                createAuthorityList("ROLE_ANONYMOUS"));
        val authorization = withClientRegistrationId(id).principal(principal).build();
        // A grant failure must not expose the token endpoint response.
        return defer(() -> manager.authorize(authorization))
                .onErrorMap(WebClientResponseException.class,
                        ignored -> new IllegalStateException(ERROR_NO_AUTHORIZED_CLIENT))
                .switchIfEmpty(error(new IllegalStateException(ERROR_NO_AUTHORIZED_CLIENT)))
                .map(client -> client.getAccessToken()).cacheInvalidateIf(ClientCredentials::needsRefresh)
                .map(OAuth2AccessToken::getTokenValue);
    }

    private static boolean needsRefresh(OAuth2AccessToken token) {
        val expiry = token.getExpiresAt();
        return expiry == null || !expiry.isAfter(now().plusSeconds(60));
    }

    private void validate(URI endpoint) {
        if (endpoint.getHost() == null || endpoint.getRawUserInfo() != null) {
            throw new IllegalArgumentException(ERROR_INVALID_ENDPOINT);
        }
        if ("https".equalsIgnoreCase(endpoint.getScheme())) {
            return;
        }
        if (!"http".equalsIgnoreCase(endpoint.getScheme())) {
            throw new IllegalArgumentException(ERROR_INVALID_ENDPOINT);
        }
        if (!allowInsecure) {
            throw new InsecureTransportException(ERROR_INSECURE_ENDPOINT);
        }
        if (warned.compareAndSet(false, true)) {
            log.warn(WARN_INSECURE_ENDPOINT);
        }
    }
}
