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
package io.sapl.node.rsocket.pdp;

import static io.sapl.node.MultiSubscriptionLimits.requirePositiveMax;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.locks.ReentrantLock;

import org.jspecify.annotations.Nullable;
import org.springframework.context.SmartLifecycle;

import io.netty.channel.unix.DomainSocketAddress;
import io.netty.handler.ssl.SslContext;
import io.rsocket.SocketAcceptor;
import io.rsocket.core.RSocketServer;
import io.rsocket.transport.netty.server.CloseableChannel;
import io.rsocket.transport.netty.server.TcpServerTransport;
import io.sapl.node.boot.SaplStartupConfigurationException;
import io.sapl.pdp.MultiplexingBlockingPolicyDecisionPoint;
import io.sapl.reactive.api.pdp.ReactivePolicyDecisionPoint;
import io.sapl.node.SubscriptionSecretsUnsealing;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import reactor.netty.ChannelBindException;
import reactor.netty.tcp.TcpServer;

/**
 * Manages the lifecycle of the RSocket PDP server. Participates in
 * Spring's {@link SmartLifecycle} for ordered startup and shutdown alongside
 * the HTTP server.
 * <p>
 * When {@code enabled} is false, the server is not started and all lifecycle
 * methods are no-ops.
 */
@Slf4j
@RequiredArgsConstructor
public class RSocketPdpServerLifecycle implements SmartLifecycle {

    private static final Duration SHUTDOWN_TIMEOUT = Duration.ofSeconds(2);

    /**
     * The RSocket protocol per frame ceiling. A single decision frame can
     * already reach this size, so any smaller inbound payload limit would
     * reject legitimate decision frames at the transport layer at runtime.
     */
    static final int PROTOCOL_PAYLOAD_CEILING = 16_777_215;

    static final String ERROR_NOT_LISTENING_ON_TCP = "The RSocket server does not listen on a TCP port.";

    static final String         ERROR_PAYLOAD_SIZE  = "SAPL Node refused to start. io.sapl.node.rsocket.maxInboundPayloadSize is %d, must be at least %d.";
    private static final String ACTION_PAYLOAD_SIZE = """
            Set io.sapl.node.rsocket.maxInboundPayloadSize to at least %d,%n\
            the RSocket protocol per frame ceiling. Lower values are not legal%n\
            because a single decision frame can already reach that size.""";

    static final String ERROR_PORT_IN_USE  = "SAPL Node refused to start. The RSocket server address %s:%d is already in use.";
    static final String ACTION_PORT_IN_USE = """
            Another process, possibly another SAPL Node, is already bound to that
            address. Either stop that process, or point this node at a free port:

              io.sapl.node.rsocket.port=<free-port>   (env IO_SAPL_NODE_RSOCKET_PORT)

            Set io.sapl.node.rsocket.enabled=false to disable the RSocket transport
            entirely.""";

    static final String WARN_CLOSE_TIMEOUT      = "RSocket server did not close within {}s: {}";
    static final String WARN_NO_AUTHENTICATION  = "RSocket server has no authentication configured.";
    static final String WARN_NO_TLS             = """
            RSocket server bound on {}:{} without TLS. Connection-setup credentials \
            (basic auth, API key, JWT) and decision payloads traverse the network in cleartext. \
            Configure io.sapl.node.rsocket.ssl.bundle, or terminate TLS at an upstream load balancer.""";
    static final String WARN_SOCKET_FILE_EXISTS = """
            Unix socket file {} already exists. Removing it before binding. \
            If another SAPL Node instance is bound to this path it will be displaced. \
            Verify your deployment if this is unexpected.""";

    private final boolean                                  enabled;
    private final String                                   bindAddress;
    private final int                                      port;
    private final @Nullable String                         socketPath;
    private final int                                      maxInboundPayloadSize;
    private final int                                      maxMultiSubscriptionCount;
    private final MultiplexingBlockingPolicyDecisionPoint  blockingPdp;
    private final ReactivePolicyDecisionPoint              pdp;
    private final SubscriptionSecretsUnsealing             secretsUnsealing;
    private final @Nullable RSocketConnectionAuthenticator authenticator;
    // Optional admission limits. When set, the acceptor is wrapped with the
    // configured connection, stream, and rate checks. When null, the raw
    // acceptor is bound unchanged.
    private final @Nullable RSocketLimiter limiter;
    // Optional TLS context. When set, the TCP server is wrapped in TLS via
    // Reactor Netty's secure() before being handed to TcpServerTransport.
    // Resolution from a Spring Boot SslBundle happens in the @Configuration.
    private final @Nullable SslContext sslContext;

    // ReentrantLock instead of synchronized to avoid carrier-thread pinning if
    // start()/stop() ever runs on a virtual thread under JDK 21.
    private final ReentrantLock        lifecycleLock = new ReentrantLock();
    private @Nullable CloseableChannel server;
    private boolean                    running;

    @Override
    public void start() {
        lifecycleLock.lock();
        try {
            if (!enabled || running) {
                return;
            }
            if (maxInboundPayloadSize < PROTOCOL_PAYLOAD_CEILING) {
                throw new SaplStartupConfigurationException(
                        ERROR_PAYLOAD_SIZE.formatted(maxInboundPayloadSize, PROTOCOL_PAYLOAD_CEILING),
                        ACTION_PAYLOAD_SIZE.formatted(PROTOCOL_PAYLOAD_CEILING));
            }
            if (authenticator != null) {
                log.info("RSocket authentication enabled");
            } else {
                log.warn(WARN_NO_AUTHENTICATION);
            }
            log.debug("RSocket max inbound payload size: {} bytes", maxInboundPayloadSize);
            SocketAcceptor acceptor = new RSocketPdpAcceptor(blockingPdp, pdp, secretsUnsealing, authenticator,
                    requirePositiveMax(maxMultiSubscriptionCount));
            if (limiter != null) {
                acceptor = limiter.wrap(acceptor);
            }
            val transport = createTransport();
            server  = bind(acceptor, transport);
            running = true;
            val scheme = sslContext != null ? "tls" : "tcp";
            if (socketPath != null) {
                log.debug("RSocket PDP server started on Unix socket {} ({})", socketPath, scheme);
            } else {
                log.debug("RSocket PDP server started on {}:{} ({})", bindAddress, boundPort(), scheme);
            }
            if (sslContext == null && socketPath == null) {
                log.warn(WARN_NO_TLS, bindAddress, boundPort());
            }
        } finally {
            lifecycleLock.unlock();
        }
    }

    @Override
    public void stop() {
        lifecycleLock.lock();
        try {
            if (!running) {
                return;
            }
            val current = server;
            if (current != null) {
                current.dispose();
                try {
                    current.onClose().block(SHUTDOWN_TIMEOUT);
                } catch (RuntimeException e) {
                    log.warn(WARN_CLOSE_TIMEOUT, SHUTDOWN_TIMEOUT.toSeconds(), e.getMessage());
                }
                server = null;
            }
            if (socketPath != null) {
                deleteSocketFile(socketPath);
            }
            running = false;
        } finally {
            lifecycleLock.unlock();
        }
    }

    @Override
    public boolean isRunning() {
        lifecycleLock.lock();
        try {
            return running;
        } finally {
            lifecycleLock.unlock();
        }
    }

    @Override
    public boolean isAutoStartup() {
        return enabled;
    }

    /**
     * @return the TCP port the server listens on. With the configured port
     * zero it is the port the operating system chose
     * @throws IllegalStateException if the server is not started or listens
     * on a Unix socket
     */
    public int boundPort() {
        lifecycleLock.lock();
        try {
            val current = server;
            if (current == null || socketPath != null) {
                throw new IllegalStateException(ERROR_NOT_LISTENING_ON_TCP);
            }
            return current.address().getPort();
        } finally {
            lifecycleLock.unlock();
        }
    }

    /**
     * Walks the cause chain to recognise the address-in-use bind failure by its
     * message. The concrete root cause varies by transport: the NIO transport
     * raises a {@code java.net.BindException}, while the native epoll transport
     * raises a Netty {@code NativeIoException} carrying errno 98. Both report
     * the in-use condition with a message containing
     * {@code "Address already in use"} (or {@code "error(-98)"}). Only this
     * condition gets the clean operator message. Every other bind failure,
     * including a {@code BindException} for an unrelated reason such as
     * "Cannot assign requested address", propagates unchanged.
     */
    static boolean isAddressInUse(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            val message = cause.getMessage();
            if (message != null && (message.contains("Address already in use") || message.contains("error(-98)"))) {
                return true;
            }
            if (cause.getCause() == cause) {
                break;
            }
        }
        return false;
    }

    private CloseableChannel bind(SocketAcceptor acceptor, TcpServerTransport transport) {
        try {
            return RSocketServer.create(acceptor).maxInboundPayloadSize(maxInboundPayloadSize)
                    .interceptors(registry -> registry.forConnection(new UnsupportedSetupInterceptor()))
                    .bindNow(transport);
        } catch (RuntimeException e) {
            if (isAddressInUse(e)) {
                val bindError  = channelBindExceptionOf(e);
                val failedHost = bindError != null ? bindError.localHost() : bindAddress;
                val failedPort = bindError != null ? bindError.localPort() : port;
                throw new SaplStartupConfigurationException(ERROR_PORT_IN_USE.formatted(failedHost, failedPort),
                        ACTION_PORT_IN_USE, e);
            }
            throw e;
        }
    }

    private static @Nullable ChannelBindException channelBindExceptionOf(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof ChannelBindException bindException) {
                return bindException;
            }
            if (cause.getCause() == cause) {
                break;
            }
        }
        return null;
    }

    private TcpServerTransport createTransport() {
        TcpServer tcpServer;
        if (socketPath != null) {
            if (Files.exists(Path.of(socketPath))) {
                log.warn(WARN_SOCKET_FILE_EXISTS, socketPath);
            }
            deleteSocketFile(socketPath);
            val path = socketPath;
            tcpServer = TcpServer.create().bindAddress(() -> new DomainSocketAddress(path));
        } else {
            tcpServer = TcpServer.create().host(bindAddress).port(port);
        }
        if (sslContext != null) {
            tcpServer = tcpServer.secure(spec -> spec.sslContext(sslContext));
        }
        return TcpServerTransport.create(tcpServer);
    }

    /**
     * Deletes the Unix socket file. Best-effort: a leftover file from a
     * previous instance must be removed before bind succeeds. If deletion
     * fails (file does not exist, or filesystem error), the subsequent bind
     * call will surface the real error.
     */
    private static void deleteSocketFile(String path) {
        try {
            Files.deleteIfExists(Path.of(path));
        } catch (IOException e) {
            log.debug("Unable to delete Unix socket file {}: {}", path, e.getMessage());
        }
    }

}
