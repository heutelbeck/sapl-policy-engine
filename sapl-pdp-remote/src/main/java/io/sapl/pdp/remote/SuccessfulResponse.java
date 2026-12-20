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

import static org.springframework.web.reactive.function.client.ExchangeFilterFunction.ofResponseProcessor;
import static org.springframework.web.reactive.function.client.WebClientResponseException.create;
import static reactor.core.publisher.Mono.error;
import static reactor.core.publisher.Mono.just;

import org.jspecify.annotations.NonNull;
import org.reactivestreams.Subscription;
import org.springframework.http.HttpHeaders;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.ExchangeFilterFunction;

import lombok.experimental.UtilityClass;
import lombok.val;
import reactor.core.publisher.BaseSubscriber;
import reactor.core.publisher.Mono;

@UtilityClass
class SuccessfulResponse {
    private static final ExchangeFilterFunction REQUIRED = ofResponseProcessor(SuccessfulResponse::check);

    static ExchangeFilterFunction requireSuccess() {
        return REQUIRED;
    }

    private static Mono<ClientResponse> check(ClientResponse response) {
        val status = response.statusCode();
        if (status.is2xxSuccessful()) {
            return just(response);
        }
        // Cancel immediately. An error response might never finish.
        response.releaseBody().subscribe(new BaseSubscriber<>() {
            @Override
            protected void hookOnSubscribe(@NonNull Subscription subscription) {
                cancel();
            }
        });
        return error(create(status.value(), "", HttpHeaders.EMPTY, null, null));
    }
}
