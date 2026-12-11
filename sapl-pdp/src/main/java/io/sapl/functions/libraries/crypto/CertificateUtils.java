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
package io.sapl.functions.libraries.crypto;

import inet.ipaddr.IPAddressString;
import lombok.experimental.UtilityClass;
import lombok.val;
import org.bouncycastle.asn1.ASN1GeneralizedTime;
import org.bouncycastle.asn1.x509.Time;
import org.bouncycastle.cert.X509CertificateHolder;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.security.cert.CertificateEncodingException;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.CertificateParsingException;
import java.security.cert.X509Certificate;
import java.util.Base64;
import java.util.Collections;
import java.util.List;

import static io.sapl.functions.libraries.crypto.CryptoConstants.CERTIFICATE_TYPE_X509;

/**
 * Utilities for working with X.509 certificates. Provides methods for parsing,
 * encoding, and extracting information
 * from certificates.
 */
@UtilityClass
public class CertificateUtils {

    private static final int SAN_TYPE_IP_ADDRESS = 7;

    static final String ERROR_VALIDITY_FRACTIONAL_SECONDS = "Certificate validity contains fractional seconds.";

    /**
     * Parses an X.509 certificate from PEM or DER format. A certificate whose
     * validity is written as GeneralizedTime with fractional seconds is
     * refused, because RFC 5280, 4.1.2.5.2 forbids them.
     *
     * @param certificateString
     * the certificate string in PEM or DER format
     *
     * @return the parsed X509Certificate
     *
     * @throws CryptoException
     * if PEM decoding fails, the decoded bytes are not DER, or the validity
     * contains fractional seconds
     * @throws CertificateException
     * if certificate parsing fails
     */
    public static X509Certificate parseCertificate(String certificateString) throws CertificateException {
        val certificateFactory = getCertificateFactory();
        val certificateBytes   = PemUtils.decodeCertificatePem(certificateString);
        val inputStream        = new ByteArrayInputStream(certificateBytes);
        val certificate        = (X509Certificate) certificateFactory.generateCertificate(inputStream);
        if (hasFractionalSecondsInValidity(certificate)) {
            throw new CryptoException(ERROR_VALIDITY_FRACTIONAL_SECONDS);
        }
        return certificate;
    }

    /**
     * Tells from the encoding of a certificate whether one of the two times of
     * its validity has fractional seconds. The times the certificate factory
     * returns do not show it: they hold milliseconds, so a fraction of zero or
     * below a millisecond is lost.
     */
    private static boolean hasFractionalSecondsInValidity(X509Certificate certificate) throws CertificateException {
        try {
            val encoded = new X509CertificateHolder(certificate.getEncoded()).toASN1Structure();
            return hasFractionalSeconds(encoded.getStartDate()) || hasFractionalSeconds(encoded.getEndDate());
        } catch (IOException exception) {
            throw new CertificateParsingException(exception.getMessage(), exception);
        }
    }

    private static boolean hasFractionalSeconds(Time time) {
        // The fraction of a GeneralizedTime follows a full stop or a comma (X.680).
        // Neither character occurs elsewhere in it. A UTCTime has no fraction.
        if (time.toASN1Primitive() instanceof ASN1GeneralizedTime generalizedTime) {
            val text = generalizedTime.getTimeString();
            return text.indexOf('.') >= 0 || text.indexOf(',') >= 0;
        }
        return false;
    }

    /**
     * Encodes a certificate to its DER byte representation.
     *
     * @param certificate
     * the X509Certificate to encode
     *
     * @return the encoded certificate bytes
     *
     * @throws CertificateEncodingException
     * if encoding fails
     */
    public static byte[] encodeCertificate(X509Certificate certificate) throws CertificateEncodingException {
        return certificate.getEncoded();
    }

    /**
     * Extracts Subject Alternative Names from a certificate.
     *
     * @param certificate
     * the X509Certificate to extract SANs from
     *
     * @return list of SubjectAlternativeName records, empty if no SANs present
     *
     * @throws CertificateParsingException
     * if extraction fails
     */
    public static List<SubjectAlternativeName> extractSubjectAlternativeNames(X509Certificate certificate)
            throws CertificateParsingException {
        val rawSans = certificate.getSubjectAlternativeNames();
        if (rawSans == null) {
            return Collections.emptyList();
        }
        return rawSans.stream().map(CertificateUtils::toSubjectAlternativeName).toList();
    }

    private static SubjectAlternativeName toSubjectAlternativeName(List<?> rawSan) {
        val type     = (Integer) rawSan.getFirst();
        val rawValue = rawSan.get(1);
        val value    = switch (rawValue) {
                     case String text when type == SAN_TYPE_IP_ADDRESS -> canonicalIpAddress(text);
                     case String text                                  -> text;
                     case byte[] der                                   -> Base64.getEncoder().encodeToString(der);
                     case null                                         -> "";
                     default                                           -> rawValue.toString();
                     };
        return new SubjectAlternativeName(type, value);
    }

    // IPv6 in the compressed lowercase form of RFC 5952. IPv4 stays dotted decimal.
    private static String canonicalIpAddress(String text) {
        if (text.indexOf(':') < 0 || text.indexOf('/') >= 0) {
            return text;
        }
        val address = new IPAddressString(text).getAddress();
        if (address == null) {
            return text;
        }
        return address.toCanonicalString();
    }

    /**
     * Gets the X.509 certificate factory instance.
     *
     * @return the CertificateFactory for X.509 certificates
     *
     * @throws CertificateException
     * if X.509 certificate factory is not available
     */
    public static CertificateFactory getCertificateFactory() throws CertificateException {
        return CertificateFactory.getInstance(CERTIFICATE_TYPE_X509);
    }
}
