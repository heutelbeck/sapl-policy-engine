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
package io.sapl.attributes.libraries;

import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import io.sapl.api.test.stream.MutableClock;
import io.sapl.api.test.stream.StreamAssertions;
import io.sapl.api.test.stream.TestTimeScheduler;
import io.sapl.attributes.libraries.JWTPolicyInformationPoint.ValidityState;
import lombok.experimental.UtilityClass;
import lombok.val;

import java.net.http.HttpClient;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static io.sapl.api.model.ValueJsonMarshaller.json;
import static io.sapl.attributes.libraries.JWTPolicyInformationPointTests.ctx;

/**
 * The attribute {@code <jwt.token>} opened for one token, and the values it is
 * expected to tell.
 */
@UtilityClass
class JWTAttributeTestSupport {

    static final Instant NOW = Instant.parse("2025-06-15T12:00:00Z");

    /**
     * @param token the text under the secrets key {@code jwt}
     * @param variables the variables of the PDP
     * @param keyServer the client that requests keys
     * @return what the attribute tells of the token until its stream ends, on a
     * clock that stands still at {@link #NOW}
     */
    static List<Value> toldOf(String token, Map<String, Value> variables, HttpClient keyServer) {
        val clock = new MutableClock(NOW);
        val pip   = new JWTPolicyInformationPoint(new JWTKeyProvider(keyServer, clock), clock,
                new TestTimeScheduler(NOW));
        return StreamAssertions.assertThat(pip.token(ctx(variables, Map.of("jwt", Value.of(token))))).drain();
    }

    /**
     * @param header the header as JSON
     * @param payload the payload as JSON
     * @param state the validity
     * @return the value the attribute tells of a token without scopes
     */
    static Value told(String header, String payload, ValidityState state) {
        return ObjectValue.builder().put("header", json(header)).put("payload", json(payload))
                .put("scopeArray", Value.EMPTY_ARRAY).put("valid", Value.of(ValidityState.VALID == state))
                .put("validity", Value.of(state.name())).build();
    }

    /**
     * @param state the validity
     * @return the value the attribute tells of a text it reads no token from
     */
    static Value toldOfNoToken(ValidityState state) {
        return told("{}", "{}", state);
    }

}
