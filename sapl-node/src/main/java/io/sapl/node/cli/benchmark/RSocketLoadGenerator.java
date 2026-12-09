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
package io.sapl.node.cli.benchmark;

import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import org.jspecify.annotations.Nullable;

import io.netty.channel.unix.DomainSocketAddress;
import io.rsocket.RSocket;
import io.rsocket.core.RSocketConnector;
import io.rsocket.exceptions.InvalidException;
import io.rsocket.exceptions.UnsupportedSetupException;
import io.rsocket.transport.netty.client.TcpClientTransport;
import io.rsocket.util.DefaultPayload;
import io.sapl.api.binary.SaplBinaryCodec;
import io.sapl.pdp.remote.RSocketClientResources;
import lombok.experimental.UtilityClass;
import lombok.RequiredArgsConstructor;
import lombok.val;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;
import reactor.netty.tcp.TcpClient;

/**
 * Reactive RSocket load generator using multiple TCP connections.
 * Saturation mode uses {@code Flux.range().flatMap()} for maximum
 * throughput with backpressure-driven concurrency. Paced mode uses
 * {@code Flux.interval()} for constant-rate sending with coordinated
 * omission correction.
 * <p>
 * Multiple connections distribute frame processing across kernel socket
 * buffers and Netty channels. The payload is pre-serialized to
 * eliminate client-side serialization overhead from the measurement.
 */
@UtilityClass
public class RSocketLoadGenerator {

    private static final int    CONVERGENCE_THRESHOLD = 5;
    private static final int    CONVERGENCE_WINDOW    = 3;
    private static final int    MAX_LATENCY_SAMPLES   = 5_000_000;
    private static final int    MAX_WARMUP_ITERATIONS = 15;
    private static final String ROUTE                 = "decide-once";
    private static final int    WARMUP_INTERVAL_SECS  = 3;

    static final String ERROR_CONNECT_FAILED = "  Error: Could not connect to %s. Is the server running and reachable?";
    static final String ERROR_FORMAT_REFUSED = "Error: The server refused the %s payload format. Choose the other format with %s.";

    private static final Duration FIRST_REQUEST_TIMEOUT = Duration.ofSeconds(5);
    private static final String   NAME_BINARY           = "SAPL binary";
    private static final String   NAME_PROTOBUF         = "protobuf";
    private static final String   OPTION_BINARY         = "--binary";
    private static final String   OPTION_PROTOBUF       = "--protobuf";

    @RequiredArgsConstructor
    private static final class LoadResources {
        private final List<RSocket> sockets;
        private final byte[]        payload;
        private final byte[]        routeBytes;
    }

    /**
     * Runs an RSocket load test against a SAPL PDP server.
     *
     * @param host the RSocket server host
     * @param port the RSocket server port
     * @param socketPath Unix domain socket path (null for TCP)
     * @param dataMimeType the data MIME type of the connections, which names the
     * format of the payload, or null for protobuf
     * @param payload pre-serialized subscription in that format
     * @param connections number of TCP connections
     * @param concurrencyPerConnection concurrency per connection
     * @param warmupSeconds warmup duration (convergence-based)
     * @param measureSeconds measurement duration
     * @param targetRate target requests per second (0 = saturation)
     * @param out writer for progress output
     * @return the benchmark result with throughput and latency distribution
     * @throws IllegalArgumentException if the server refuses the payload format
     */
    public static LoadtestOutcome run(String host, int port, String socketPath, @Nullable String dataMimeType,
            byte[] payload, int connections, int concurrencyPerConnection, int warmupSeconds, int measureSeconds,
            int targetRate, PrintWriter out) {
        try (val clientResources = RSocketClientResources.acquire()) {
            val totalConcurrency = connections * concurrencyPerConnection;
            val sockets          = connectAll(host, port, socketPath, connections,
                    clientResources.configure(TcpClient.create()), dataMimeType, out);

            if (sockets.isEmpty()) {
                return new LoadtestOutcome(null, 0);
            }

            val res = new LoadResources(sockets, payload, ROUTE.getBytes(StandardCharsets.UTF_8));

            try {
                requireFormatAccepted(res, dataMimeType);
                val endpoint = socketPath != null ? "unix://" + socketPath : host + ":" + port;
                out.printf("  Connected %d socket(s) to %s, %d concurrent/conn = %d total%n", connections, endpoint,
                        concurrencyPerConnection, totalConcurrency);

                if (warmupSeconds > 0) {
                    warmupUntilConverged(res, totalConcurrency, out);
                }

                val ops      = new AtomicLong(0);
                val failures = new AtomicLong(0);
                val latency  = new LatencyCollector(MAX_LATENCY_SAMPLES);
                val start    = System.nanoTime();

                if (targetRate > 0) {
                    runPacedPhase(res, totalConcurrency, measureSeconds, targetRate, ops, failures, latency);
                } else {
                    runSaturationPhase(res, totalConcurrency, measureSeconds, ops, failures, latency);
                }

                val elapsed    = (System.nanoTime() - start) / 1_000_000_000.0;
                val throughput = ops.get() / elapsed;

                if (targetRate > 0) {
                    out.printf("  %d conns x %d concurrent @ %d req/s target: %.0f req/s actual%n", connections,
                            concurrencyPerConnection, targetRate, throughput);
                } else {
                    out.printf("  %d conns x %d concurrent: %.0f req/s%n", connections, concurrencyPerConnection,
                            throughput);
                }
                if (failures.get() > 0) {
                    out.printf("  %d request(s) failed (error response or transport error)%n", failures.get());
                }
                out.flush();

                val label = targetRate > 0
                        ? "rsocket-%dc-%dw-%dr".formatted(connections, concurrencyPerConnection, targetRate)
                        : "rsocket-%dc-%dw".formatted(connections, concurrencyPerConnection);
                return new LoadtestOutcome(
                        BenchmarkResult.fromIterations(label, 1, List.of(throughput), latency.toLatency()),
                        failures.get());
            } finally {
                for (val s : sockets) {
                    s.dispose();
                }
            }
        }
    }

    private static List<RSocket> connectAll(String host, int port, String socketPath, int connections, TcpClient client,
            @Nullable String dataMimeType, PrintWriter out) {
        val endpoint = socketPath != null ? "unix://" + socketPath : "rsocket://" + host + ":" + port;
        val sockets  = new ArrayList<RSocket>(connections);
        for (int i = 0; i < connections; i++) {
            val rsocket = connect(host, port, socketPath, client, dataMimeType);
            if (rsocket == null || rsocket.isDisposed()) {
                out.println(ERROR_CONNECT_FAILED.formatted(endpoint));
                sockets.forEach(RSocket::dispose);
                return List.of();
            }
            sockets.add(rsocket);
        }
        return sockets;
    }

    private static @Nullable RSocket connect(String host, int port, @Nullable String socketPath, TcpClient client,
            @Nullable String dataMimeType) {
        val transport = TcpClientTransport
                .create(socketPath != null ? client.remoteAddress(() -> new DomainSocketAddress(socketPath))
                        : client.host(host).port(port));
        val connector = RSocketConnector.create();
        if (dataMimeType != null) {
            connector.dataMimeType(dataMimeType);
        }
        try {
            return connector.connect(transport).block();
        } catch (Exception ignored) {
            // A refused or unreachable endpoint surfaces here as a connect exception.
            return null;
        }
    }

    // There is no fallback to the other format: a server that refuses the format
    // of the first request ends the load test.
    private static void requireFormatAccepted(LoadResources res, @Nullable String dataMimeType) {
        try {
            sendOnce(res, 0).block(FIRST_REQUEST_TIMEOUT);
        } catch (UnsupportedSetupException | InvalidException refusal) {
            if (SaplBinaryCodec.MIME_TYPE.equals(dataMimeType)) {
                throw new IllegalArgumentException(ERROR_FORMAT_REFUSED.formatted(NAME_BINARY, OPTION_PROTOBUF),
                        refusal);
            }
            throw new IllegalArgumentException(ERROR_FORMAT_REFUSED.formatted(NAME_PROTOBUF, OPTION_BINARY), refusal);
        } catch (RuntimeException unanswered) {
            // The measurement counts requests that fail for another reason.
        }
    }

    private static Mono<Void> sendOnce(LoadResources res, int workerIndex) {
        val rsocket = res.sockets.get(workerIndex % res.sockets.size());
        val payload = DefaultPayload.create(res.payload, res.routeBytes);
        return rsocket.requestResponse(payload).doOnNext(r -> r.release()).then();
    }

    private static void runSaturationPhase(LoadResources res, int totalConcurrency, int seconds, AtomicLong ops,
            AtomicLong failures, LatencyCollector latency) {
        val running = new AtomicBoolean(true);
        Schedulers.parallel().schedule(() -> running.set(false), seconds, TimeUnit.SECONDS);

        Flux.range(0, totalConcurrency).flatMap(worker -> Mono.defer(() -> {
            val sendTime = System.nanoTime();
            return sendOnce(res, worker).doOnSuccess(ignored -> {
                latency.addSample(System.nanoTime() - sendTime);
                ops.incrementAndGet();
            }).onErrorResume(e -> {
                failures.incrementAndGet();
                return Mono.empty();
            });
        }).repeat(running::get), totalConcurrency).blockLast();
    }

    private static void runPacedPhase(LoadResources res, int totalConcurrency, int seconds, int targetRate,
            AtomicLong ops, AtomicLong failures, LatencyCollector latency) {
        val workerCount = res.sockets.size();
        // Round up so the aggregate rate covers the target. Plain integer division
        // silently caps below the requested rate (e.g. target=100 / 8 workers => 12
        // each => 96 total).
        val ratePerWorker    = Math.max(1, Math.ceilDiv(targetRate, workerCount));
        val workerIntervalNs = 1_000_000_000L / ratePerWorker;
        val ticksPerWorker   = (long) ratePerWorker * seconds;
        val concPerWorker    = Math.max(1, totalConcurrency / workerCount);

        Flux.range(0, workerCount)
                .flatMap(worker -> Flux.using(() -> Schedulers.newSingle("pacer-" + worker, true),
                        pacer -> Flux.interval(Duration.ofNanos(workerIntervalNs), pacer).take(ticksPerWorker)
                                .onBackpressureDrop().flatMap(tick -> Mono.defer(() -> {
                                    val sendTime = System.nanoTime();
                                    return sendOnce(res, worker).doOnSuccess(ignored -> {
                                        latency.addSample(System.nanoTime() - sendTime);
                                        ops.incrementAndGet();
                                    }).onErrorResume(e -> {
                                        failures.incrementAndGet();
                                        return Mono.empty();
                                    });
                                }), concPerWorker),
                        Scheduler::dispose), workerCount)
                .blockLast();
    }

    private static void warmupUntilConverged(LoadResources res, int totalConcurrency, PrintWriter out) {
        out.print("  Warmup: ");
        val samples = new long[MAX_WARMUP_ITERATIONS];
        for (int i = 0; i < MAX_WARMUP_ITERATIONS; i++) {
            val ops     = new AtomicLong(0);
            val discard = new LatencyCollector(1);
            runSaturationPhase(res, totalConcurrency, WARMUP_INTERVAL_SECS, ops, new AtomicLong(0), discard);
            val rps = ops.get() / WARMUP_INTERVAL_SECS;
            out.printf("%d/s ", rps);
            out.flush();
            samples[i] = rps;

            if (isConverged(samples, i)) {
                out.println("(converged)");
                return;
            }
        }
        out.println("(max iterations)");
    }

    private static boolean isConverged(long[] samples, int currentIndex) {
        if (currentIndex < CONVERGENCE_WINDOW - 1) {
            return false;
        }
        val current = samples[currentIndex];
        for (int j = 1; j < CONVERGENCE_WINDOW; j++) {
            val prev = samples[currentIndex - j];
            if (prev > 0 && Math.abs(current - prev) * 100 / prev > CONVERGENCE_THRESHOLD) {
                return false;
            }
        }
        return true;
    }

}
