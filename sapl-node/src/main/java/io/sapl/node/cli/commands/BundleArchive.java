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

import static io.sapl.pdp.configuration.ExtensionFiles.SEALED_SECRETS_FILE;
import static io.sapl.pdp.configuration.ExtensionFiles.SECRETS_FILE;
import static io.sapl.pdp.configuration.ExtensionFiles.isExtensionFile;
import static io.sapl.pdp.configuration.ExtensionFiles.isExtensionSecretsFile;
import static io.sapl.pdp.configuration.ExtensionFiles.isSealedExtensionSecretsFile;
import static io.sapl.pdp.configuration.bundle.BundleManifest.MANIFEST_FILENAME;
import static io.sapl.pdp.configuration.bundle.BundleParser.registerEntryName;
import static io.sapl.secrets.ValueSealer.hasSealedShape;
import static java.nio.charset.StandardCharsets.UTF_8;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.charset.CharacterCodingException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import org.jspecify.annotations.Nullable;

import io.sapl.api.model.Value;
import lombok.experimental.UtilityClass;
import lombok.val;

/** Reads the archive without interpreting or requiring a current manifest. */
@UtilityClass
class BundleArchive {

    static final int          MAX_ENTRIES     = 1000;
    static final int          MAX_NAME_LENGTH = 255;
    private static final long MAX_BYTES       = 256L * 1024 * 1024;
    private static final long MAX_RATIO       = 100;

    static final String ERROR_ARCHIVE_TOO_LARGE = "The bundle exceeds the total size limit of %d bytes.";
    static final String ERROR_COMPRESSION_RATIO = "The bundle exceeds the maximum compression ratio of %d to 1.";
    static final String ERROR_INVALID_NAME      = "The bundle contains an invalid entry name.";
    static final String ERROR_INVALID_TEXT      = "Bundle entry '%s' is not valid UTF-8.";
    static final String ERROR_MIXED_SECRETS     = "The bundle mixes plaintext and sealed secrets.";
    static final String ERROR_NOT_SEALED        = "Bundle entry '%s' does not contain sealed secrets.";
    static final String ERROR_TOO_MANY_ENTRIES  = "The bundle contains more than %d entries.";
    static final String ERROR_UNEXPECTED_ENTRY  = "The bundle contains an unexpected entry '%s'.";

    static Map<String, String> read(Path path) throws IOException {
        val contents = new HashMap<String, String>();
        val names    = new HashSet<String>();
        try (val file = FileChannel.open(path); val zip = new ZipInputStream(Channels.newInputStream(file))) {
            val      length    = file.size();
            val      directory = new BundleZipDirectory(file);
            long     total     = 0;
            ZipEntry entry;
            while ((entry = nextEntry(zip)) != null) {
                val name = entry.getName();
                registerEntryName(names, name);
                if (names.size() > MAX_ENTRIES) {
                    throw new IOException(ERROR_TOO_MANY_ENTRIES.formatted(MAX_ENTRIES));
                }
                checkName(name);
                val bytes = readEntry(zip, total, length);
                total += bytes.length;
                directory.record(entry);
                contents.put(name, decode(name, bytes));
            }
            if (!contents.isEmpty()) {
                directory.verify(length);
            }
        }
        checkSecrets(contents);
        return contents;
    }

    private static @Nullable ZipEntry nextEntry(ZipInputStream zip) throws IOException {
        try {
            return zip.getNextEntry();
        } catch (IllegalArgumentException e) {
            // Some JDKs report malformed UTF-8 in local names as an unchecked exception.
            throw new IOException(ERROR_INVALID_NAME, e);
        }
    }

    private static void checkName(String name) throws IOException {
        if (name.length() > MAX_NAME_LENGTH || name.contains("..") || name.contains("/") || name.contains("\\")
                || name.indexOf('\0') >= 0 || !isBundleFile(name)) {
            throw new IOException(ERROR_UNEXPECTED_ENTRY.formatted(name));
        }
    }

    private static boolean isBundleFile(String name) {
        return name.endsWith(".sapl") || "pdp.json".equals(name) || MANIFEST_FILENAME.equals(name)
                || isExtensionFile(name) || isPlaintext(name) || isSealed(name);
    }

    private static boolean isPlaintext(String name) {
        return SECRETS_FILE.equals(name) || isExtensionSecretsFile(name);
    }

    private static boolean isSealed(String name) {
        return SEALED_SECRETS_FILE.equals(name) || isSealedExtensionSecretsFile(name);
    }

    private static void checkSecrets(Map<String, String> contents) throws IOException {
        val plain = contents.keySet().stream().anyMatch(BundleArchive::isPlaintext);
        for (val entry : contents.entrySet()) {
            if (isSealed(entry.getKey())) {
                if (plain) {
                    throw new IOException(ERROR_MIXED_SECRETS);
                }
                if (!hasSealedShape(Value.ofJson(entry.getValue()))) {
                    throw new IOException(ERROR_NOT_SEALED.formatted(entry.getKey()));
                }
            }
        }
    }

    private static byte[] readEntry(ZipInputStream zip, long previous, long length) throws IOException {
        val out    = new ByteArrayOutputStream();
        val buffer = new byte[8192];
        int read;
        while ((read = zip.read(buffer)) != -1) {
            val total = previous + out.size() + read;
            if (total > MAX_BYTES) {
                throw new IOException(ERROR_ARCHIVE_TOO_LARGE.formatted(MAX_BYTES));
            }
            if (total > Math.min(length, MAX_BYTES) * MAX_RATIO) {
                throw new IOException(ERROR_COMPRESSION_RATIO.formatted(MAX_RATIO));
            }
            out.write(buffer, 0, read);
        }
        return out.toByteArray();
    }

    private static String decode(String name, byte[] bytes) throws IOException {
        try {
            return UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            throw new IOException(ERROR_INVALID_TEXT.formatted(name), e);
        }
    }
}
