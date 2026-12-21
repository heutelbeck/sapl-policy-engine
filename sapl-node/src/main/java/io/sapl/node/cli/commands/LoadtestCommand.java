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
package io.sapl.node.cli.commands;

import io.sapl.api.binary.SaplBinaryCodec;
import io.sapl.api.model.jackson.SaplJacksonModule;
import io.sapl.api.proto.SaplProtobufCodec;
import io.sapl.node.cli.benchmark.*;
import io.sapl.node.cli.options.RemoteConnectionOptions;
import io.sapl.node.cli.options.SubscriptionInputOptions;
import io.sapl.node.cli.options.TransportOptions;
import io.sapl.node.cli.support.SubscriptionResolver;
import org.jspecify.annotations.Nullable;
import lombok.val;
import picocli.CommandLine.ArgGroup;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Locale;
import java.util.concurrent.Callable;

/**
 * Load tests a running SAPL PDP server via HTTP or RSocket. Measures server
 * throughput and per-request latency distribution under controlled
 * concurrency. For embedded PDP benchmarking, use {@code sapl benchmark}
 * instead.
 */
// @formatter:off
@Command(
    name = "loadtest",
    mixinStandardHelpOptions = true,
    header = "Load test a running SAPL PDP server.",
    description = { """
        Measures server throughput and per-request latency distribution
        under controlled concurrency. Supports saturation mode (as fast
        as possible) and paced mode (--rate) with coordinated omission
        correction for accurate latency measurement under controlled load.

        Both HTTP and RSocket modes use reactive request pipelines and
        pre-serialize the request payload to eliminate client-side
        overhead from the measurement.

        HTTP sends JSON (--json, the default). RSocket sends the SAPL
        binary format (--rsocket or --binary) or protobuf (--protobuf).
        The load test does not fall back to the other format. If the
        server refuses the chosen format, the load test ends with an
        error.

        For embedded PDP benchmarking, use 'sapl benchmark' instead.
        """ },
    exitCodeListHeading = "%nExit Codes:%n",
    exitCodeList = {
        " 0:Load test completed successfully",
        " 1:Error during load test",
        " 2:Invalid command line"
    },
    footerHeading = "%nExamples:%n",
    footer = { """
          # HTTP load test against a running server
          sapl loadtest --url http://localhost:8080 -s '{"role":"admin"}' -a '"read"' -r '"doc"'

          # RSocket load test
          sapl loadtest --rsocket --host localhost --port 7000 -s '{"role":"admin"}' -a '"read"' -r '"doc"'

          # With custom concurrency and output
          sapl loadtest --url http://localhost:8080 --concurrency 128 --measurement-seconds 30 -o ./results -s '"alice"' -a '"read"' -r '"doc"'

          # RSocket with connection tuning
          sapl loadtest --rsocket --connections 8 --vt-per-connection 512 -s '"alice"' -a '"read"' -r '"doc"'

        See Also: sapl-benchmark(1)
        """ }
)
// @formatter:on
public class LoadtestCommand implements Callable<Integer> {

    static final String ERROR_OUTPUT_DIR_CREATION            = "Error: Could not create output directory: %s";
    static final String ERROR_RSOCKET_OPTION_WITHOUT_RSOCKET = "Error: --host and --port require --rsocket, --protobuf or --binary.";
    static final String ERROR_SUBSCRIPTION_MISSING           = "Error: Subscription is required. Use -s/-a/-r or -f.";

    private static final String DEFAULT_URL          = "http://localhost:8080";
    private static final String DEFAULT_RSOCKET_HOST = "localhost";
    private static final int    DEFAULT_RSOCKET_PORT = 7000;

    private static final DateTimeFormatter TIMESTAMP_FORMAT = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    @Spec
    private CommandSpec spec;

    @Option(names = "--url", description = "HTTP server URL (default: http://localhost:8080). Not with --rsocket, --protobuf or --binary")
    private String url;

    @ArgGroup(exclusive = true)
    private TransportOptions transport;

    @Option(names = "--host", description = "RSocket server host (default: localhost). Requires --rsocket, --protobuf or --binary")
    private String host;

    @Option(names = "--port", description = "RSocket server port (default: 7000). Requires --rsocket, --protobuf or --binary")
    private Integer port;

    @Option(names = "--socket-path", description = "Unix domain socket path for RSocket (alternative to host/port)")
    private String socketPath;

    @Option(names = "--insecure", description = "Skip TLS certificate verification (development only)")
    private boolean insecure;

    @Option(names = "--concurrency", defaultValue = "64", description = "Concurrent in-flight requests for HTTP (default: ${DEFAULT-VALUE})")
    private int concurrency;

    @Option(names = "--connections", defaultValue = "8", description = "Number of TCP connections for RSocket (default: ${DEFAULT-VALUE})")
    private int connections;

    @Option(names = "--vt-per-connection", defaultValue = "512", description = "Virtual threads per RSocket connection (default: ${DEFAULT-VALUE})")
    private int vtPerConnection;

    @Option(names = "--rate", defaultValue = "0", description = "Target request rate in req/s (0 = saturation, default: ${DEFAULT-VALUE})")
    private int rate;

    @ArgGroup(exclusive = true)
    private WarmupOptions warmup = new WarmupOptions();

    @Option(names = "--measurement-seconds", defaultValue = "10", description = "Measurement duration in seconds (default: ${DEFAULT-VALUE})")
    private int measureSeconds;

    @Option(names = { "-o", "--output" }, description = "Output directory for results (Markdown, CSV)")
    private Path output;

    @Option(names = "--label", description = "Label for the report (e.g., 'Server pinned to CPUs 0-7')")
    private String label;

    @Option(names = "--machine-readable", defaultValue = "false", description = "Output single-line parseable results for script integration")
    private boolean machineReadable;

    @ArgGroup(exclusive = true, multiplicity = "0..1", heading = "%nSubscription Input:%n")
    private SubscriptionInputOptions subscriptionInput;

    /**
     * Runs the load test and writes results.
     *
     * @return 0 on success, 1 on error
     */
    @Override
    public Integer call() {
        val out = spec.commandLine().getOut();
        val err = spec.commandLine().getErr();
        try {
            if (subscriptionInput == null) {
                err.println(ERROR_SUBSCRIPTION_MISSING);
                return 1;
            }

            val selected = transport != null ? transport : new TransportOptions();
            if (selected.usesRsocket() && url != null) {
                err.println(RemoteConnectionOptions.ERROR_URL_WITH_RSOCKET);
                return 1;
            }
            if (!selected.usesRsocket() && (host != null || port != null)) {
                err.println(ERROR_RSOCKET_OPTION_WITHOUT_RSOCKET);
                return 1;
            }
            val warmupSeconds = warmupSeconds();
            val httpUrl       = url != null ? url : DEFAULT_URL;
            val rsocketHost   = host != null ? host : DEFAULT_RSOCKET_HOST;
            val rsocketPort   = port != null ? port : DEFAULT_RSOCKET_PORT;

            val mapper       = JsonMapper.builder().addModule(new SaplJacksonModule()).build();
            val subscription = SubscriptionResolver.resolve(subscriptionInput, mapper);
            val timestamp    = LocalDateTime.now(ZoneId.systemDefault()).format(TIMESTAMP_FORMAT);

            if (output != null) {
                Files.createDirectories(output);
            }

            final LoadtestOutcome outcome;
            final LoadtestContext ctx;

            try (val silent = machineReadable
                    ? new PrintWriter(OutputStream.nullOutputStream(), false, StandardCharsets.UTF_8)
                    : null) {
                val progressOut = silent != null ? silent : out;

                if (selected.usesRsocket()) {
                    val binary = !selected.protobuf;
                    ctx = rsocketContext(rsocketHost, rsocketPort, socketPath, connections, vtPerConnection,
                            warmupSeconds, measureSeconds, timestamp, label);
                    if (!machineReadable) {
                        if (socketPath != null) {
                            out.println("RSocket load test: unix://%s".formatted(socketPath));
                        } else {
                            out.println("RSocket load test: rsocket://%s:%d".formatted(rsocketHost, rsocketPort));
                        }
                    }
                    if (!machineReadable) {
                        out.println("Payload format: %s".formatted(binary ? "SAPL binary" : "protobuf"));
                    }
                    if (binary) {
                        outcome = RSocketLoadGenerator.run(rsocketHost, rsocketPort, socketPath,
                                SaplBinaryCodec.MIME_TYPE, SaplBinaryCodec.writeAuthorizationSubscription(subscription),
                                connections, vtPerConnection, warmupSeconds, measureSeconds, rate, progressOut);
                    } else {
                        outcome = RSocketLoadGenerator.run(rsocketHost, rsocketPort, socketPath, null,
                                SaplProtobufCodec.writeAuthorizationSubscription(subscription), connections,
                                vtPerConnection, warmupSeconds, measureSeconds, rate, progressOut);
                    }
                } else {
                    val body = mapper.writeValueAsString(subscription).getBytes(StandardCharsets.UTF_8);
                    ctx = LoadtestContext.http(httpUrl, concurrency, warmupSeconds, measureSeconds, timestamp, label);
                    if (!machineReadable) {
                        out.println("HTTP load test: %s".formatted(httpUrl));
                    }
                    outcome = HttpLoadGenerator.run(httpUrl, body, concurrency, warmupSeconds, measureSeconds, rate,
                            insecure, progressOut);
                }
            }

            val result = outcome.result();
            if (result == null) {
                return 1;
            }

            val results = new ArrayList<BenchmarkResult>();
            results.add(result);

            if (machineReadable) {
                printMachineReadable(result, out);
            } else {
                printLatency(result, out);
            }

            if (output != null) {
                BenchmarkReportWriter.writeLoadtestReports(results, ctx, output, err);
                if (!machineReadable) {
                    out.println("Results written to: " + output);
                }
            }

            return outcome.failures() > 0 ? 1 : 0;
        } catch (IllegalArgumentException e) {
            err.println(e.getMessage());
            return 1;
        } catch (IOException e) {
            err.println(ERROR_OUTPUT_DIR_CREATION.formatted(e.getMessage()));
            return 1;
        }
    }

    @Nullable
    Integer warmupSeconds() {
        return warmup.untilConverged ? null : warmup.seconds;
    }

    static LoadtestContext rsocketContext(String host, int port, @Nullable String socketPath, int connections,
            int vtPerConnection, @Nullable Integer warmupSeconds, int measureSeconds, String timestamp,
            @Nullable String label) {
        val byHostPort = LoadtestContext.rsocket(host, port, connections, vtPerConnection, warmupSeconds,
                measureSeconds, timestamp, label);
        if (socketPath == null) {
            return byHostPort;
        }
        return new LoadtestContext(byHostPort.protocol(), "unix://" + socketPath, byHostPort.concurrency(),
                byHostPort.connections(), byHostPort.vtPerConnection(), byHostPort.warmupSeconds(),
                byHostPort.measureSeconds(), byHostPort.timestamp(), byHostPort.label());
    }

    private static void printMachineReadable(BenchmarkResult result, PrintWriter out) {
        out.printf(Locale.US, "THROUGHPUT:%.2f%n", result.mean());
        val latency = result.latency();
        if (latency != null) {
            out.printf(Locale.US, "LATENCY:%.0f:%.0f:%.0f:%.0f:%.0f%n", latency.p50(), latency.p90(), latency.p99(),
                    latency.p999(), latency.max());
        }
        out.flush();
    }

    private static void printLatency(BenchmarkResult result, PrintWriter out) {
        val latency = result.latency();
        if (latency == null) {
            return;
        }
        out.println("  Latency:");
        out.printf(Locale.US, "    p50:   %.1f us%n", latency.p50() / 1000.0);
        out.printf(Locale.US, "    p90:   %.1f us%n", latency.p90() / 1000.0);
        out.printf(Locale.US, "    p99:   %.1f us%n", latency.p99() / 1000.0);
        out.printf(Locale.US, "    p99.9: %.1f us%n", latency.p999() / 1000.0);
        out.printf(Locale.US, "    max:   %.1f us%n", latency.max() / 1000.0);
        out.flush();
    }

    private static class WarmupOptions {
        @Option(names = "--warmup-seconds", description = "Warmup duration in seconds (default: 5, zero skips warmup).")
        private int seconds = 5;

        @Option(names = "--warmup-until-converged", description = "Warm up until throughput stabilizes, for at most 15 intervals of 3 seconds.")
        private boolean untilConverged;
    }

}
