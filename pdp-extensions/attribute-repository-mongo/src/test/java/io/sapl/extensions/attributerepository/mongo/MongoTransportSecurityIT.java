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
package io.sapl.extensions.attributerepository.mongo;

import static io.sapl.extensions.attributerepository.mongo.MongoRepositoryStore.ERROR_DATABASE_FAILED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.mongodb.MongoDBContainer;
import org.testcontainers.utility.MountableFile;

import com.mongodb.MongoTimeoutException;

import io.sapl.api.test.tls.TestTlsMaterial;
import io.sapl.extensions.attributerepository.AttributeRepositoryProvider;
import io.sapl.extensions.attributerepository.TransportSecurityContractTests;
import lombok.val;

/**
 * Connects to MongoDB in clear text and with TLS. The repository needs a
 * replica set, so the database that requires TLS starts one of its own, since
 * the container of Testcontainers starts it without TLS. MongoDB requires a
 * chain of trust for TLS and checks a client certificate only when the client
 * presents one.
 */
@DisplayName("MongoDB with and without TLS")
class MongoTransportSecurityIT extends TransportSecurityContractTests {

    private static final String   IMAGE       = "mongo:8.0";
    private static final int      PORT        = 27017;
    private static final Duration WAIT        = Duration.ofSeconds(60);
    private static final String   IDENTITY    = "/certs/identity.pem";
    private static final String   CERTIFICATE = "/certs/certificate.pem";
    private static final String   REPLICA_SET = "rs0";
    private static final String   INITIATE    = "rs.initiate({_id: '" + REPLICA_SET
            + "', members: [{_id: 0, host: 'localhost:" + PORT + "'}]})";
    private static final String   IS_PRIMARY  = "db.hello().isWritablePrimary";

    /** The error code of the driver for a wait for a server that ran out of time. */
    private static final int NO_SERVER_IN_TIME = new MongoTimeoutException("").getCode();

    private MongoDBContainer    plain;
    private GenericContainer<?> tls;

    @Override
    protected AttributeRepositoryProvider provider() {
        return new MongoAttributeRepositoryProvider();
    }

    @Override
    protected Endpoint startPlainServer() {
        plain = new MongoDBContainer(IMAGE).withReplicaSet();
        plain.start();
        return new Endpoint(plain.getHost(), plain.getFirstMappedPort());
    }

    @Override
    protected Endpoint startTlsServer(TestTlsMaterial material, Path directory) {
        tls = new GenericContainer<>(IMAGE).withExposedPorts(PORT)
                .withCopyToContainer(MountableFile.forHostPath(identity(material, directory), 0644), IDENTITY)
                .withCopyToContainer(MountableFile.forHostPath(material.certificateFile(), 0644), CERTIFICATE)
                .withCommand("--replSet", REPLICA_SET, "--bind_ip_all", "--tlsMode", "requireTLS",
                        "--tlsCertificateKeyFile", IDENTITY, "--tlsCAFile", CERTIFICATE,
                        "--tlsAllowConnectionsWithoutCertificates", "--tlsDisabledProtocols", "TLS1_0,TLS1_1,TLS1_2")
                .waitingFor(Wait.forLogMessage(".*Waiting for connections.*", 1));
        tls.start();
        shell(INITIATE);
        await().atMost(WAIT).until(() -> shell(IS_PRIMARY).contains("true"));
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

    /**
     * The driver waits for a server it can use and gives up when its time is
     * over, whatever kept it from connecting.
     */
    @Override
    protected void assertConnectionRefused(Throwable failure) {
        assertThat(failure).isInstanceOf(IllegalStateException.class)
                .hasMessage(ERROR_DATABASE_FAILED.formatted(NO_SERVER_IN_TIME));
    }

    @Override
    protected Map<String, Object> fields(Endpoint endpoint) {
        return Map.of("host", endpoint.host(), "port", endpoint.port(), "database", "sapl");
    }

    /** MongoDB reads its certificate and key from one file. */
    private static Path identity(TestTlsMaterial material, Path directory) {
        try {
            val identity = directory.resolve("identity.pem");
            Files.writeString(identity,
                    Files.readString(material.certificateFile(), StandardCharsets.US_ASCII)
                            + Files.readString(material.privateKeyFile(), StandardCharsets.US_ASCII),
                    StandardCharsets.US_ASCII);
            return identity;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private String shell(String script) {
        try {
            return tls.execInContainer("mongosh", "--quiet", "--tls", "--tlsCAFile", CERTIFICATE, "--host", "localhost",
                    "--eval", script).getStdout();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
