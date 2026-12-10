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
package io.sapl.attributes.http;

import lombok.val;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.Base64;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

/**
 * A server on a local port that takes one connection, answers as its script
 * tells, and then waits until the client hangs up. It serves the cases a
 * well-behaved server never produces: no answer, an answer that stalls, an
 * answer that never ends, an answer without TLS to a TLS handshake.
 */
final class ScriptedServer implements AutoCloseable {

    @FunctionalInterface
    interface Script {
        void answer(Connection connection) throws IOException;
    }

    private final ServerSocket            listener;
    private final AtomicReference<Socket> accepted     = new AtomicReference<>();
    private final CompletableFuture<Void> clientHungUp = new CompletableFuture<>();

    private ScriptedServer(ServerSocket listener) {
        this.listener = listener;
    }

    /**
     * @return a server that reads the head of the request and then answers
     */
    static ScriptedServer answering(Script script) throws IOException {
        return start(connection -> {
            connection.readRequestHead();
            script.answer(connection);
        });
    }

    /**
     * @return a server that answers as soon as the client has sent its first
     * byte, whatever the client sends
     */
    static ScriptedServer answeringFirstByte(Script script) throws IOException {
        return start(connection -> {
            connection.readFirstByte();
            script.answer(connection);
        });
    }

    private static ScriptedServer start(Script script) throws IOException {
        val server = new ScriptedServer(new ServerSocket(0, 1, InetAddress.getLoopbackAddress()));
        Thread.ofVirtual().start(() -> server.serve(script));
        return server;
    }

    String url(String scheme) {
        return "%s://127.0.0.1:%d".formatted(scheme, listener.getLocalPort());
    }

    /**
     * @return a future that completes once the client has closed its connection
     */
    CompletableFuture<Void> clientHungUp() {
        return clientHungUp;
    }

    private void serve(Script script) {
        try (val socket = listener.accept()) {
            accepted.set(socket);
            val connection = new Connection(socket);
            try {
                script.answer(connection);
                connection.readUntilClientHangsUp();
            } catch (IOException e) {
                // A connection that breaks is a connection the client gave up.
            }
            clientHungUp.complete(null);
        } catch (IOException e) {
            // The test ended before a client connected.
        }
    }

    @Override
    public void close() throws IOException {
        listener.close();
        val socket = accepted.get();
        if (socket != null) {
            socket.close();
        }
    }

    static final class Connection {

        private static final int     WEB_SOCKET_FINAL_TEXT_FRAME = 0x81;
        private static final int     WEB_SOCKET_RESERVED_BIT     = 0x40;
        private static final String  WEB_SOCKET_GUID             = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";
        private static final Pattern WEB_SOCKET_KEY              = Pattern.compile("(?i)sec-websocket-key: *(\\S+)");

        private final Socket        socket;
        private final InputStream   in;
        private final OutputStream  out;
        private final StringBuilder requestHead = new StringBuilder();

        private Connection(Socket socket) throws IOException {
            this.socket = socket;
            this.in     = socket.getInputStream();
            this.out    = socket.getOutputStream();
        }

        void write(String text) throws IOException {
            out.write(text.getBytes(StandardCharsets.UTF_8));
            out.flush();
        }

        /**
         * Answers the WebSocket handshake the client has sent with the
         * switch of protocols.
         */
        void acceptWebSocket() throws IOException {
            val key = WEB_SOCKET_KEY.matcher(requestHead).results().map(match -> match.group(1)).findFirst()
                    .orElseThrow(() -> new IOException("The request is no WebSocket handshake."));
            write("""
                    HTTP/1.1 101 Switching Protocols\r
                    Upgrade: websocket\r
                    Connection: Upgrade\r
                    """);
            write("Sec-WebSocket-Accept: " + webSocketAccept(key) + "\r\n\r\n");
        }

        /**
         * Sends a text of up to 125 bytes as one WebSocket message.
         */
        void sendWebSocketText(String text) throws IOException {
            val payload = text.getBytes(StandardCharsets.UTF_8);
            out.write(WEB_SOCKET_FINAL_TEXT_FRAME);
            out.write(payload.length);
            out.write(payload);
            out.flush();
        }

        /**
         * Sends a text frame with a reserved bit set, which no WebSocket may
         * send without an extension.
         */
        void sendWebSocketFrameWithReservedBit() throws IOException {
            out.write(WEB_SOCKET_FINAL_TEXT_FRAME | WEB_SOCKET_RESERVED_BIT);
            out.write(0);
            out.flush();
        }

        private static String webSocketAccept(String key) {
            try {
                val digest = MessageDigest.getInstance("SHA-1")
                        .digest((key + WEB_SOCKET_GUID).getBytes(StandardCharsets.US_ASCII));
                return Base64.getEncoder().encodeToString(digest);
            } catch (NoSuchAlgorithmException e) {
                throw new IllegalStateException(e);
            }
        }

        /**
         * Lets the given time pass on the connection.
         *
         * @return whether the client is still connected after that time
         */
        boolean stayIdleFor(Duration time) throws IOException {
            val deadline = System.nanoTime() + time.toNanos();
            try {
                for (var remaining = time.toMillis(); remaining > 0; remaining = (deadline - System.nanoTime())
                        / 1_000_000L) {
                    socket.setSoTimeout((int) remaining);
                    if (in.read() == -1) {
                        return false;
                    }
                }
                return true;
            } catch (SocketTimeoutException e) {
                return true;
            } finally {
                socket.setSoTimeout(0);
            }
        }

        void hangUp() throws IOException {
            socket.close();
        }

        private void readFirstByte() throws IOException {
            if (in.read() == -1) {
                throw new EOFException();
            }
        }

        private void readRequestHead() throws IOException {
            var matched = 0;
            while (matched < 4) {
                val read = in.read();
                if (read == -1) {
                    break;
                }
                requestHead.append((char) read);
                val expected = matched % 2 == 0 ? '\r' : '\n';
                if (read == expected) {
                    matched++;
                } else {
                    matched = read == '\r' ? 1 : 0;
                }
            }
        }

        private void readUntilClientHangsUp() throws IOException {
            while (in.read() != -1) {
                // What the client still sends is of no interest.
            }
        }
    }
}
