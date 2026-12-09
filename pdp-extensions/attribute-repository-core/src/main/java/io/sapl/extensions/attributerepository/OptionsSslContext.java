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
package io.sapl.extensions.attributerepository;

import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;
import java.security.KeyManagementException;
import java.security.SecureRandom;
import java.util.function.Supplier;

import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLContextSpi;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLServerSocketFactory;
import javax.net.ssl.SSLSessionContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;

import org.springframework.boot.ssl.SslBundle;
import org.springframework.boot.ssl.SslOptions;

import lombok.val;

/**
 * The SSL context of an SSL bundle whose sockets and engines enable only the
 * cipher suites and protocols the options of the bundle name. The SSL context
 * a bundle creates itself leaves its options to whoever connects with it.
 *
 * @since 5.0.0
 */
final class OptionsSslContext extends SSLContext {

    static final String ERROR_UNSUPPORTED_OPTIONS = "The options of the SSL bundle name a cipher suite or a protocol that this JVM does not support.";

    private OptionsSslContext(SSLContext context, SslOptions options) {
        super(new Spi(context, options), context.getProvider(), context.getProtocol());
    }

    /**
     * @param sslBundle the trust, the keys and the options of a connection
     * @return an SSL context of the bundle that applies its options
     * @throws InvalidSettingsException if the options name a cipher suite or a
     * protocol the JVM does not support
     */
    static SSLContext of(SslBundle sslBundle) {
        val context = sslBundle.createSslContext();
        val options = sslBundle.getOptions();
        if (!options.isSpecified()) {
            return context;
        }
        val restricted = new OptionsSslContext(context, options);
        try {
            // An engine refuses names the JVM does not support, the parameters alone do not.
            restricted.createSSLEngine();
        } catch (IllegalArgumentException e) {
            throw new InvalidSettingsException(ERROR_UNSUPPORTED_OPTIONS, e);
        }
        return restricted;
    }

    /** Enables in the parameters only the cipher suites and protocols the options name. */
    private static void restrict(SSLParameters parameters, SslOptions options) {
        val ciphers   = options.getCiphers();
        val protocols = options.getEnabledProtocols();
        if (ciphers != null) {
            parameters.setCipherSuites(ciphers);
        }
        if (protocols != null) {
            parameters.setProtocols(protocols);
        }
    }

    private static final class Spi extends SSLContextSpi {

        private final SSLContext context;
        private final SslOptions options;

        private Spi(SSLContext context, SslOptions options) {
            this.context = context;
            this.options = options;
        }

        @Override
        protected void engineInit(KeyManager[] keyManagers, TrustManager[] trustManagers, SecureRandom random)
                throws KeyManagementException {
            context.init(keyManagers, trustManagers, random);
        }

        @Override
        protected SSLSocketFactory engineGetSocketFactory() {
            return new OptionsSocketFactory(context.getSocketFactory(), options);
        }

        @Override
        protected SSLServerSocketFactory engineGetServerSocketFactory() {
            return context.getServerSocketFactory();
        }

        @Override
        protected SSLEngine engineCreateSSLEngine() {
            return restricted(context::createSSLEngine);
        }

        @Override
        protected SSLEngine engineCreateSSLEngine(String host, int port) {
            return restricted(() -> context.createSSLEngine(host, port));
        }

        @Override
        protected SSLSessionContext engineGetServerSessionContext() {
            return context.getServerSessionContext();
        }

        @Override
        protected SSLSessionContext engineGetClientSessionContext() {
            return context.getClientSessionContext();
        }

        @Override
        protected SSLParameters engineGetDefaultSSLParameters() {
            val parameters = context.getDefaultSSLParameters();
            restrict(parameters, options);
            return parameters;
        }

        @Override
        protected SSLParameters engineGetSupportedSSLParameters() {
            return context.getSupportedSSLParameters();
        }

        private SSLEngine restricted(Supplier<SSLEngine> creation) {
            val engine     = creation.get();
            val parameters = engine.getSSLParameters();
            restrict(parameters, options);
            engine.setSSLParameters(parameters);
            return engine;
        }
    }

    private static final class OptionsSocketFactory extends SSLSocketFactory {

        /** Creates a socket with the socket factory of the bundle. */
        @FunctionalInterface
        private interface SocketCreation {
            Socket create() throws IOException;
        }

        private final SSLSocketFactory factory;
        private final SslOptions       options;

        private OptionsSocketFactory(SSLSocketFactory factory, SslOptions options) {
            this.factory = factory;
            this.options = options;
        }

        @Override
        public Socket createSocket() throws IOException {
            return restricted(factory::createSocket);
        }

        @Override
        public Socket createSocket(String host, int port) throws IOException {
            return restricted(() -> factory.createSocket(host, port));
        }

        @Override
        public Socket createSocket(String host, int port, InetAddress localHost, int localPort) throws IOException {
            return restricted(() -> factory.createSocket(host, port, localHost, localPort));
        }

        @Override
        public Socket createSocket(InetAddress host, int port) throws IOException {
            return restricted(() -> factory.createSocket(host, port));
        }

        @Override
        public Socket createSocket(InetAddress address, int port, InetAddress localAddress, int localPort)
                throws IOException {
            return restricted(() -> factory.createSocket(address, port, localAddress, localPort));
        }

        @Override
        public Socket createSocket(Socket socket, String host, int port, boolean autoClose) throws IOException {
            return restricted(() -> factory.createSocket(socket, host, port, autoClose));
        }

        @Override
        public String[] getDefaultCipherSuites() {
            val ciphers = options.getCiphers();
            return ciphers == null ? factory.getDefaultCipherSuites() : ciphers;
        }

        @Override
        public String[] getSupportedCipherSuites() {
            return factory.getSupportedCipherSuites();
        }

        private Socket restricted(SocketCreation creation) throws IOException {
            val socket = creation.create();
            if (socket instanceof SSLSocket sslSocket) {
                val parameters = sslSocket.getSSLParameters();
                restrict(parameters, options);
                sslSocket.setSSLParameters(parameters);
            }
            return socket;
        }
    }
}
