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
package io.sapl.extensions.mqtt;

import io.sapl.api.model.TextValue;
import io.sapl.api.model.Value;
import lombok.experimental.UtilityClass;
import lombok.val;

import javax.net.ssl.TrustManagerFactory;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;

/**
 * Reads the certificates an MQTT broker is verified against from the text the
 * secrets of the PDP hold for it. The text is one or more PEM blocks of the
 * type CERTIFICATE with nothing but whitespace around them. Nothing of it is
 * written to a file.
 */
@UtilityClass
class TrustedCertificates {

    static final String ERROR_TRUSTED_CERTIFICATES_NO_PEM = "The trustedCertificates of the MQTT broker must be a text of PEM certificates.";

    /**
     * The largest text that is read. A text of PEM certificates holds ASCII only,
     * so its characters are its bytes.
     */
    static final int MAX_TRUSTED_CERTIFICATES_BYTES = 1_048_576;

    private static final String BEGIN_CERTIFICATE = "-----BEGIN CERTIFICATE-----";
    private static final String END_CERTIFICATE   = "-----END CERTIFICATE-----";

    /**
     * Builds the trust of a connection in memory. Only the certificates of the text
     * are trusted.
     *
     * @param trustedCertificates the value the secrets hold as trusted certificates
     * @return a trust manager factory that trusts the certificates of the text and
     * no other
     * @throws IllegalArgumentException if the value is no text of PEM certificates
     * or the text is larger than {@link #MAX_TRUSTED_CERTIFICATES_BYTES}. The
     * message does not repeat the value.
     */
    static TrustManagerFactory trustManagerFactory(Value trustedCertificates) {
        try {
            val trusted = KeyStore.getInstance(KeyStore.getDefaultType());
            trusted.load(null, null);
            var number = 0;
            for (val certificate : certificates(trustedCertificates)) {
                trusted.setCertificateEntry("trusted-" + number++, certificate);
            }
            val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            factory.init(trusted);
            return factory;
        } catch (GeneralSecurityException | IOException e) {
            throw new IllegalArgumentException(ERROR_TRUSTED_CERTIFICATES_NO_PEM, e);
        }
    }

    // The certificate factory of the JDK skips text around the blocks, reads a
    // block of any type whose content is a certificate and reads an empty text as
    // no certificate. So the blocks are taken apart here and each is handed to the
    // factory alone.
    private static List<Certificate> certificates(Value trustedCertificates) throws CertificateException {
        if (!(trustedCertificates instanceof TextValue(var pem)) || pem.length() > MAX_TRUSTED_CERTIFICATES_BYTES) {
            throw noPem();
        }
        val factory      = CertificateFactory.getInstance("X.509");
        val certificates = new ArrayList<Certificate>();
        var position     = skipWhitespace(pem, 0);
        while (position < pem.length()) {
            val content = position + BEGIN_CERTIFICATE.length();
            val end     = pem.startsWith(BEGIN_CERTIFICATE, position) ? pem.indexOf(END_CERTIFICATE, content) : -1;
            if (end < 0) {
                throw noPem();
            }
            certificates.add(certificate(factory, pem.substring(content, end)));
            position = skipWhitespace(pem, end + END_CERTIFICATE.length());
        }
        if (certificates.isEmpty()) {
            throw noPem();
        }
        return certificates;
    }

    // The block must hold exactly the encoding of one certificate. The factory
    // alone would also read a certificate with bytes behind it and a certificate
    // that is PEM text once more.
    private static Certificate certificate(CertificateFactory factory, String content) throws CertificateException {
        val encoded     = decoded(withoutWhitespace(content));
        val certificate = factory.generateCertificate(new ByteArrayInputStream(encoded));
        if (!Arrays.equals(certificate.getEncoded(), encoded)) {
            throw noPem();
        }
        return certificate;
    }

    private static byte[] decoded(String base64) {
        try {
            return Base64.getDecoder().decode(base64);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(ERROR_TRUSTED_CERTIFICATES_NO_PEM, e);
        }
    }

    private static IllegalArgumentException noPem() {
        return new IllegalArgumentException(ERROR_TRUSTED_CERTIFICATES_NO_PEM);
    }

    private static int skipWhitespace(String text, int from) {
        var position = from;
        while (position < text.length() && isWhitespace(text.charAt(position))) {
            position++;
        }
        return position;
    }

    private static String withoutWhitespace(String text) {
        val kept = new StringBuilder(text.length());
        for (var i = 0; i < text.length(); i++) {
            if (!isWhitespace(text.charAt(i))) {
                kept.append(text.charAt(i));
            }
        }
        return kept.toString();
    }

    private static boolean isWhitespace(char character) {
        return character == ' ' || character == '\t' || character == '\r' || character == '\n';
    }
}
