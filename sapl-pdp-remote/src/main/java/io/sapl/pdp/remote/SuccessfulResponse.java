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

import org.reactivestreams.Subscription;
import org.springframework.http.HttpHeaders;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.ExchangeFilterFunction;
import org.springframework.web.reactive.function.client.WebClientResponseException;

import lombok.experimental.UtilityClass;
import lombok.val;
import reactor.core.publisher.BaseSubscriber;
import reactor.core.publisher.Mono;

@UtilityClass
class SuccessfulResponse {
    static final ExchangeFilterFunction REQUIRED = ExchangeFilterFunction
            .ofResponseProcessor(SuccessfulResponse::check);

    private static Mono<ClientResponse> check(ClientResponse response) {
        val status = response.statusCode();
        if (status.is2xxSuccessful()) {
            return Mono.just(response);
        }
        // Cancel immediately. An error response might never finish.
        response.releaseBody().subscribe(new BaseSubscriber<>() {
            @Override
            protected void hookOnSubscribe(Subscription subscription) {
                cancel();
            }
        });
        return Mono.error(WebClientResponseException.create(status.value(), "", HttpHeaders.EMPTY, null, null));
    }
}
