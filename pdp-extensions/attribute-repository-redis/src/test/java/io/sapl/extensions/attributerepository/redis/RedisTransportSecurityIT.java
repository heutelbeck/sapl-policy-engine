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
package io.sapl.extensions.attributerepository.redis;

import static io.sapl.extensions.attributerepository.redis.RedisRepositoryStore.ERROR_DATABASE_FAILED;
import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;

import com.redis.testcontainers.RedisContainer;

import io.lettuce.core.RedisConnectionException;
import io.sapl.api.test.tls.TestTlsMaterial;
import io.sapl.extensions.attributerepository.AttributeRepositoryProvider;
import io.sapl.extensions.attributerepository.TransportSecurityContractTests;

/**
 * Connects to Redis in clear text and with TLS.
 */
@DisplayName("Redis with and without TLS")
class RedisTransportSecurityIT extends TransportSecurityContractTests {

    private static final String IMAGE       = "redis:8";
    private static final int    PORT        = 6379;
    private static final String KEY         = "/certs/key.pem";
    private static final String CERTIFICATE = "/certs/certificate.pem";

    private RedisContainer      plain;
    private GenericContainer<?> tls;

    @Override
    protected AttributeRepositoryProvider provider() {
        return new RedisAttributeRepositoryProvider();
    }

    @Override
    protected Endpoint startPlainServer() {
        plain = new RedisContainer(DockerImageName.parse(IMAGE));
        plain.start();
        return new Endpoint(plain.getHost(), plain.getFirstMappedPort());
    }

    @Override
    protected Endpoint startTlsServer(TestTlsMaterial material, Path directory) {
        tls = new GenericContainer<>(IMAGE).withExposedPorts(PORT)
                .withCopyToContainer(MountableFile.forHostPath(material.privateKeyFile(), 0644), KEY)
                .withCopyToContainer(MountableFile.forHostPath(material.certificateFile(), 0644), CERTIFICATE)
                .withCommand("redis-server", "--port", "0", "--tls-port", String.valueOf(PORT), "--tls-cert-file",
                        CERTIFICATE, "--tls-key-file", KEY, "--tls-ca-cert-file", CERTIFICATE, "--tls-auth-clients",
                        "no", "--tls-protocols", "TLSv1.3")
                .waitingFor(Wait.forLogMessage(".*Ready to accept connections.*", 1));
        tls.start();
        return new Endpoint(tls.getHost(), tls.getFirstMappedPort());
    }

    @Override
    protected void stopServers() {
        if (plain != null) {
            plain.stop();
        }
        if (tls != null) {
            tls.stop();
        }
    }

    /** The driver reports every connection it could not establish as the same failure. */
    @Override
    protected void assertConnectionRefused(Throwable failure) {
        assertThat(failure).isInstanceOf(IllegalStateException.class)
                .hasMessage(ERROR_DATABASE_FAILED.formatted(RedisConnectionException.class.getSimpleName()));
    }

    @Override
    protected Map<String, Object> fields(Endpoint endpoint) {
        return Map.of("host", endpoint.host(), "port", endpoint.port());
    }
}
