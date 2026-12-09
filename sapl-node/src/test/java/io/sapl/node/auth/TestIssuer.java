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

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.function.UnaryOperator;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;

import lombok.val;

/**
 * An OpenID Connect issuer for a node under test. It answers the discovery
 * and the key set a node asks an issuer for, and signs tokens with its key.
 */
final class TestIssuer implements AutoCloseable {

    private static final String KEY_ID       = "test-key";
    private static final int    KEY_BITS     = 2048;
    private static final String KEY_SET_PATH = "/keys";

    private final RSAKey     key;
    private final HttpServer server;

    TestIssuer() throws IOException, JOSEException {
        key    = new RSAKeyGenerator(KEY_BITS).keyID(KEY_ID).keyUse(KeyUse.SIGNATURE).generate();
        server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        answer("/.well-known/openid-configuration", """
                {"issuer": "%s", "jwks_uri": "%s"}""".formatted(url(), url() + KEY_SET_PATH));
        answer(KEY_SET_PATH, new JWKSet(key.toPublicJWK()).toString());
        server.start();
    }

    String url() {
        return "http://localhost:" + server.getAddress().getPort();
    }

    /**
     * Signs a token of this issuer.
     *
     * @param claims adds the claims of the token to those of the issuer
     * @return the token
     */
    String token(UnaryOperator<JWTClaimsSet.Builder> claims) throws JOSEException {
        val token = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(KEY_ID).build(),
                claims.apply(new JWTClaimsSet.Builder().issuer(url())).build());
        token.sign(new RSASSASigner(key));
        return token.serialize();
    }

    @Override
    public void close() {
        server.stop(0);
    }

    private void answer(String path, String json) {
        val body = json.getBytes(StandardCharsets.UTF_8);
        server.createContext(path, exchange -> {
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
    }
}
