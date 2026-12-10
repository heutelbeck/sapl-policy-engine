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
package io.sapl.node.auth;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.nimbusds.jose.JOSEException;

import io.netty.buffer.ByteBufAllocator;
import io.netty.buffer.Unpooled;
import io.rsocket.ConnectionSetupPayload;
import io.rsocket.core.DefaultConnectionSetupPayload;
import io.rsocket.frame.SetupFrameCodec;
import io.rsocket.metadata.AuthMetadataCodec;
import io.rsocket.util.DefaultPayload;
import io.sapl.node.http.NodeRequests;
import io.sapl.node.rsocket.pdp.RSocketConnectionAuthenticator;
import io.sapl.node.http.PdpHttpPaths;
import lombok.val;
import reactor.test.StepVerifier;

@DirtiesContext
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@DisplayName("A node with OAuth2 that verifies the tokens of an issuer")
class Oauth2TokenExpiryTests {

    private static final String   ATTRIBUTE_API       = "/api/attributes/volatile/read";
    private static final String   BODY                = """
            {"name": "test.value"}""";
    private static final String   INVALID_TOKEN       = "Bearer error=\"invalid_token\"";
    private static final Duration LIFETIME            = Duration.ofMinutes(10);
    private static final int      KEEP_ALIVE_MILLIS   = 20_000;
    private static final int      MAX_LIFETIME_MILLIS = 90_000;
    private static final String   METADATA_MIME_TYPE  = "message/x.rsocket.authentication.v0";
    private static final String   SUBSCRIPTION        = """
            {"subject": "alice", "action": "read", "resource": "file"}""";
    private static final String   DATA_MIME_TYPE      = "application/x-protobuf";
    private static final Duration VERIFY_TIMEOUT      = Duration.ofSeconds(10);

    private static TestIssuer issuer;

    @TempDir
    static Path pdpDirectory;

    @LocalServerPort
    int port;

    @Autowired
    RSocketConnectionAuthenticator rsocketAuthenticator;

    @DynamicPropertySource
    static void nodeTrustingTheIssuer(DynamicPropertyRegistry registry) throws IOException, JOSEException {
        issuer = new TestIssuer();
        registry.add("io.sapl.pdp.embedded.config-path", pdpDirectory::toString);
        registry.add("io.sapl.pdp.embedded.policies-path", pdpDirectory::toString);
        registry.add("io.sapl.node.allow-no-auth", () -> "false");
        registry.add("io.sapl.node.allow-api-key-auth", () -> "false");
        registry.add("io.sapl.node.allow-basic-auth", () -> "false");
        registry.add("io.sapl.node.allow-oauth2-auth", () -> "true");
        registry.add("io.sapl.node.rsocket.port", () -> "0");
        registry.add("server.ssl.enabled", () -> "false");
        registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", issuer::url);
    }

    @AfterAll
    static void closeIssuer() {
        issuer.close();
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = { ATTRIBUTE_API, PdpHttpPaths.DECIDE_ONCE, PdpHttpPaths.MULTI_DECIDE_ALL_ONCE,
            PdpHttpPaths.DECIDE })
    @DisplayName("a token of the issuer without an expiry is refused as an invalid token on every HTTP API")
    void whenTokenHasNoExpiryThenRefusedAsInvalidToken(String path) throws Exception {
        val response = send(path, BODY, tokenWithoutExpiry());

        assertThat(response).satisfies(
                actual -> assertThat(actual.statusCode()).isEqualTo(HttpStatus.UNAUTHORIZED.value()),
                actual -> assertThat(actual.headers().allValues(HttpHeaders.WWW_AUTHENTICATE)).singleElement()
                        .asString().startsWith(INVALID_TOKEN));
    }

    @Test
    @DisplayName("a token of the issuer with an expiry is accepted on the Attribute API and the SAPL HTTP API")
    void whenTokenHasExpiryThenAccepted() throws Exception {
        val token = tokenWithExpiry();

        assertThat(send(ATTRIBUTE_API, BODY, token).statusCode()).isEqualTo(HttpStatus.NOT_FOUND.value());
        assertThat(send(PdpHttpPaths.DECIDE_ONCE, SUBSCRIPTION, token).statusCode()).isEqualTo(HttpStatus.OK.value());
    }

    @Test
    @DisplayName("a token of the issuer without an expiry is refused over RSocket")
    void whenTokenHasNoExpiryThenRSocketConnectionRefused() throws Exception {
        val setup = setupWithBearer(tokenWithoutExpiry());

        StepVerifier.create(rsocketAuthenticator.authenticate(setup)).expectError().verify(VERIFY_TIMEOUT);
    }

    @Test
    @DisplayName("a token of the issuer with an expiry is accepted over RSocket, and the connection ends with the token")
    void whenTokenHasExpiryThenRSocketConnectionAcceptedUntilExpiry() throws Exception {
        val setup = setupWithBearer(tokenWithExpiry());

        StepVerifier.create(rsocketAuthenticator.authenticate(setup))
                .assertNext(result -> assertThat(result.expiresAt()).isAfter(Instant.now())).expectComplete()
                .verify(VERIFY_TIMEOUT);
    }

    private static String tokenWithoutExpiry() throws JOSEException {
        return issuer.token(claims -> claims.subject("alice").issueTime(new Date()));
    }

    private static String tokenWithExpiry() throws JOSEException {
        return issuer.token(claims -> claims.subject("alice").issueTime(new Date())
                .expirationTime(Date.from(Instant.now().plus(LIFETIME))));
    }

    private HttpResponse<String> send(String path, String body, String token) throws IOException, InterruptedException {
        return NodeRequests.send(port, "POST", path, body, HttpHeaders.AUTHORIZATION, "Bearer " + token);
    }

    private static ConnectionSetupPayload setupWithBearer(String token) {
        val metadata = AuthMetadataCodec.encodeBearerMetadata(ByteBufAllocator.DEFAULT, token.toCharArray());
        val frame    = SetupFrameCodec.encode(ByteBufAllocator.DEFAULT, false, KEEP_ALIVE_MILLIS, MAX_LIFETIME_MILLIS,
                METADATA_MIME_TYPE, DATA_MIME_TYPE, DefaultPayload.create(Unpooled.EMPTY_BUFFER, metadata));
        return new DefaultConnectionSetupPayload(frame);
    }
}
