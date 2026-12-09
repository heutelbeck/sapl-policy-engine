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

import static io.sapl.attributes.repository.AttributeValue.ABSENT;
import static io.sapl.attributes.repository.PublishResult.APPLIED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.DockerImageName;

import io.lettuce.core.RedisURI;
import io.lettuce.core.ScanArgs;
import io.lettuce.core.ScanIterator;
import io.lettuce.core.cluster.RedisClusterClient;
import io.lettuce.core.cluster.SlotHash;
import io.sapl.api.model.Value;
import io.sapl.attributes.repository.AttributeAddress;
import io.sapl.attributes.repository.AttributeFilter;
import io.sapl.attributes.repository.AttributeOperation.Put;
import io.sapl.attributes.repository.AttributeValue.Present;
import io.sapl.attributes.repository.PublishResult;
import io.sapl.attributes.repository.TimeToLive;
import io.sapl.attributes.repository.Transaction;
import io.sapl.extensions.attributerepository.ContractRecorder;
import io.sapl.extensions.attributerepository.PersistentAttributeRepository;
import io.sapl.extensions.attributerepository.TransportSecurity;

import lombok.val;

/**
 * The repository on a Redis Cluster of three masters. The PDP ids are chosen
 * so that their keys lie on every master, so a client that does not follow
 * the cluster fails. The masters listen on the loopback interface only, so
 * their cluster bus needs no TLS.
 */
@DisplayName("Persistent attribute repository on a Redis Cluster")
class RedisClusterRepositoryIT {

    private static final int           MASTERS   = 3;
    private static final int           SLOTS     = 16_384;
    private static final Duration      WAIT      = Duration.ofSeconds(20);
    private static final AtomicInteger INSTANCES = new AtomicInteger();
    private static final String        PDP_ID    = "alpha";

    /**
     * The ports the masters may get. They and their cluster bus ports lie
     * below the ephemeral ports, so neither the operating system nor Docker
     * gives one of them to a socket that asked for any port.
     */
    private static final int FIRST_RESERVABLE_PORT = 14_000;
    private static final int LAST_RESERVABLE_PORT  = 15_999;
    private static final int BUS_PORT_OFFSET       = 10_000;

    private static final String PORT_LOCK_FILE           = "sapl-java-test-port-%d.lock";
    private static final String ERROR_TOO_FEW_FREE_PORTS = "Fewer than %d ports are free for the masters of the Redis Cluster.";

    /** The locks of the reserved ports, held until the cluster is stopped. */
    private static final List<FileChannel> PORT_LOCKS = new ArrayList<>();

    /** The one address of these tests. Only the PDP id tells its values apart. */
    private static final AttributeAddress ADDRESS = new AttributeAddress(Value.of("alice"), "user.role", List.of());

    private static GenericContainer<?> cluster;
    private static int                 seedPort;

    private final String                              prefix       = "cluster_" + INSTANCES.incrementAndGet();
    private final List<PersistentAttributeRepository> repositories = new ArrayList<>();

    @BeforeAll
    static void startCluster() throws Exception {
        val ports = reservePorts();
        seedPort = ports.getFirst();
        val servers = ports.stream().map(
                port -> "redis-server --port %d --cluster-enabled yes --cluster-config-file nodes-%d.conf --bind 127.0.0.1 --cluster-bus-port-protected-mode no --appendonly no --save '' --daemonize yes"
                        .formatted(port, port))
                .collect(Collectors.joining(" && "));
        cluster = new GenericContainer<>(DockerImageName.parse("redis:8")).withNetworkMode("host").withCommand("sh",
                "-c", servers + " && sleep infinity");
        cluster.start();
        for (val port : ports) {
            await().atMost(WAIT).until(() -> cluster.execInContainer("redis-cli", "-p", String.valueOf(port), "ping")
                    .getStdout().contains("PONG"));
        }
        val create = new ArrayList<>(List.of("redis-cli", "--cluster", "create"));
        ports.forEach(port -> create.add("127.0.0.1:" + port));
        create.add("--cluster-yes");
        cluster.execInContainer(create.toArray(String[]::new));
        await().atMost(WAIT).until(() -> ports.stream().allMatch(port -> {
            try {
                return cluster.execInContainer("redis-cli", "-p", String.valueOf(port), "cluster", "info").getStdout()
                        .contains("cluster_state:ok");
            } catch (IOException e) {
                return false;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }));
    }

    @AfterAll
    static void stopCluster() throws IOException {
        if (cluster != null) {
            cluster.stop();
        }
        for (val lock : PORT_LOCKS) {
            lock.close();
        }
        PORT_LOCKS.clear();
    }

    /**
     * Closes the repositories and waits until each closed its store, since a
     * read after close is answered only then. Then deletes the keys of the
     * prefix on every master.
     */
    @AfterEach
    void closeRepositoriesAndDeleteKeys() {
        repositories.forEach(PersistentAttributeRepository::close);
        repositories.forEach(repository -> repository.get(PDP_ID, ADDRESS));
        val client = RedisClusterClient.create(RedisURI.create("127.0.0.1", seedPort));
        try (val connection = client.connect()) {
            val commands = connection.sync();
            val keys     = ScanIterator.scan(commands, ScanArgs.Builder.matches("{" + prefix + ":*")).stream().toList();
            if (!keys.isEmpty()) {
                commands.del(keys.toArray(String[]::new));
            }
        } finally {
            client.shutdown();
        }
    }

    @Test
    @DisplayName("values of PDP ids on every master are written, read, listed and counted")
    void whenPdpIdsOnEveryMasterThenWrittenAndRead() {
        val repository = repository();

        for (val pdpId : pdpIdsOnEveryMaster()) {
            assertThat(publish(repository, pdpId, new Put(ADDRESS, Value.of(pdpId)))).isEqualTo(APPLIED);

            assertThat(repository.get(pdpId, ADDRESS)).isEqualTo(new Present(Value.of(pdpId)));
            assertThat(repository.list(pdpId, AttributeFilter.ALL.withName("user.role"), 0, 10)).hasSize(1);
            assertThat(repository.count(pdpId, AttributeFilter.ALL.withLibrary("user"))).isOne();
        }
    }

    @Test
    @DisplayName("another application notices a change of a PDP id on any master")
    void whenChangedThenAnotherApplicationNotices() {
        val writer   = repository();
        val reader   = repository();
        val recorder = ContractRecorder.recording();
        reader.registerListener(recorder);
        val pdpIds = pdpIdsOnEveryMaster();
        for (val pdpId : pdpIds) {
            reader.subscribe(pdpId, Set.of(ADDRESS), recorder.answer());
        }
        await().atMost(WAIT).until(() -> recorder.told().stream().filter(ContractRecorder.Answer.class::isInstance)
                .count() == pdpIds.size());

        for (val pdpId : pdpIds) {
            assertThat(publish(writer, pdpId, new Put(ADDRESS, Value.of(1)))).isEqualTo(APPLIED);
        }

        await().atMost(WAIT).untilAsserted(() -> assertThat(pdpIds).allSatisfy(
                pdpId -> assertThat(recorder.changesOf(pdpId, ADDRESS)).contains(new Present(Value.of(1)))));
    }

    @Test
    @DisplayName("a time to live ends on every master")
    void whenTimeToLivePassesThenValueEnds() {
        val repository = repository();
        val pdpIds     = pdpIdsOnEveryMaster();
        for (val pdpId : pdpIds) {
            assertThat(publish(repository, pdpId,
                    new Put(ADDRESS, Value.of(1), new TimeToLive.Limited(Duration.ofSeconds(1))))).isEqualTo(APPLIED);
        }

        await().atMost(WAIT).untilAsserted(() -> assertThat(pdpIds)
                .allSatisfy(pdpId -> assertThat(repository.get(pdpId, ADDRESS)).isEqualTo(ABSENT)));
    }

    private PersistentAttributeRepository repository() {
        val fields     = new Binder(new MapConfigurationPropertySource(
                Map.of("host", "127.0.0.1", "port", seedPort, "cluster", true, "key-prefix", prefix)));
        val repository = new PersistentAttributeRepository(
                new RedisAttributeRepositoryProvider().createStore(fields, TransportSecurity.plainText()));
        repositories.add(repository);
        return repository;
    }

    /** One PDP id per master, whose keys lie in the slots that master holds. */
    private List<String> pdpIdsOnEveryMaster() {
        val pdpIds = new ArrayList<String>();
        for (var master = 0; master < MASTERS; master++) {
            val first = master * SLOTS / MASTERS;
            val last  = (master + 1) * SLOTS / MASTERS - 1;
            pdpIds.add(IntStream.iterate(0, i -> i + 1).mapToObj(i -> "pdp" + i).filter(pdpId -> {
                val slot = SlotHash.getSlot(prefix + ":" + pdpId);
                return slot >= first + 1 && slot <= last - 1;
            }).findFirst().orElseThrow());
        }
        return pdpIds;
    }

    private static PublishResult publish(PersistentAttributeRepository repository, String pdpId, Put put) {
        val result = new CompletableFuture<PublishResult>();
        repository.publish(Transaction.of(pdpId, put), result::complete);
        return result.orTimeout(WAIT.toSeconds(), TimeUnit.SECONDS).join();
    }

    /**
     * Reserves a port per master, each free together with its cluster bus port.
     * A reserved port stays reserved until the cluster is stopped, so no other
     * test process gets it, also not between the choice and the start of the
     * masters. Choosing a free port alone would not do that.
     */
    private static List<Integer> reservePorts() throws IOException {
        val ports = new ArrayList<Integer>();
        for (var port = FIRST_RESERVABLE_PORT; port <= LAST_RESERVABLE_PORT && ports.size() < MASTERS; port++) {
            if (reserve(port)) {
                ports.add(port);
            }
        }
        if (ports.size() < MASTERS) {
            throw new IllegalStateException(ERROR_TOO_FEW_FREE_PORTS.formatted(MASTERS));
        }
        return ports;
    }

    /**
     * Takes the locks of a port and of its cluster bus port, unless another
     * process holds one of them or listens on one of the ports.
     */
    private static boolean reserve(int port) throws IOException {
        val lock = portLock(port);
        if (lock == null) {
            return false;
        }
        val busLock = portLock(port + BUS_PORT_OFFSET);
        if (busLock == null) {
            lock.close();
            return false;
        }
        if (isFree(port) && isFree(port + BUS_PORT_OFFSET)) {
            PORT_LOCKS.add(lock);
            PORT_LOCKS.add(busLock);
            return true;
        }
        lock.close();
        busLock.close();
        return false;
    }

    /**
     * The locked file of a port, or {@code null} if another process holds its
     * lock. The operating system releases the lock when the process ends, so a
     * file left behind never blocks a later run.
     */
    private static FileChannel portLock(int port) throws IOException {
        val file    = Path.of(System.getProperty("java.io.tmpdir"), PORT_LOCK_FILE.formatted(port));
        val channel = FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        if (channel.tryLock() == null) {
            channel.close();
            return null;
        }
        return channel;
    }

    /** Whether no socket listens on the port of the loopback interface. */
    private static boolean isFree(int port) {
        try (val socket = new ServerSocket(port, 1, InetAddress.getLoopbackAddress())) {
            return socket.isBound();
        } catch (IOException e) {
            return false;
        }
    }
}
