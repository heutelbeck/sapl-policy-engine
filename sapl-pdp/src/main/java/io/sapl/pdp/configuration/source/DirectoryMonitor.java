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
package io.sapl.pdp.configuration.source;

import java.io.IOException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.NotDirectoryException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.BiConsumer;
import java.util.function.BiPredicate;

import org.apache.commons.io.IOCase;

import io.sapl.api.stream.EngineThreads;
import lombok.val;

/** Compares complete, single-level directory listings. A failed scan leaves the previous listing intact. */
final class DirectoryMonitor {

    static final String       THREAD_NAME      = "sapl-FileAlterationMonitor";
    private static final long POLL_INTERVAL_MS = 500;
    private static final long STOP_TIMEOUT_MS  = 5000;

    private final Path                                     directory;
    private final BiPredicate<String, BasicFileAttributes> filter;
    private final BiConsumer<Listing, Listing>             onScan;
    private volatile boolean                               closed;
    private Thread                                         worker;
    private Listing                                        previous;

    DirectoryMonitor(Path directory,
            BiPredicate<String, BasicFileAttributes> filter,
            BiConsumer<Listing, Listing> onScan) {
        this.directory = directory;
        this.filter    = filter;
        this.onScan    = onScan;
    }

    /** Capture the baseline before the synchronous first delivery. */
    void initialize() {
        previous = scan();
    }

    synchronized void start() {
        if (!closed) {
            worker = Thread.ofPlatform().name(THREAD_NAME)
                    .uncaughtExceptionHandler(EngineThreads.uncaughtFailureLogger()).start(this::poll);
        }
    }

    void close() {
        final Thread running;
        synchronized (this) {
            closed  = true;
            running = worker;
        }
        if (running == null || running == Thread.currentThread()) {
            return;
        }
        running.interrupt();
        try {
            running.join(STOP_TIMEOUT_MS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void poll() {
        try {
            while (!closed) {
                Thread.sleep(POLL_INTERVAL_MS);
                val current = scan();
                if (current != null && !closed) {
                    onScan.accept(previous, current);
                    previous = current;
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private Listing scan() {
        val entries = new TreeMap<String, FileState>(IOCase.SYSTEM::checkCompareTo);
        try (val paths = Files.newDirectoryStream(directory)) {
            for (val path : paths) {
                final BasicFileAttributes attributes;
                try {
                    attributes = Files.readAttributes(path, BasicFileAttributes.class);
                } catch (NoSuchFileException e) {
                    // Ignore a dangling symlink or an entry removed during enumeration.
                    continue;
                }
                val fileName = path.getFileName();
                if (fileName != null && filter.test(fileName.toString(), attributes)) {
                    entries.put(fileName.toString(), new FileState(attributes.lastModifiedTime(), attributes.size()));
                }
            }
            // An open directory handle can survive a move. Its missing entries must
            // not look like individual file removals at the original path.
            if (!Files.readAttributes(directory, BasicFileAttributes.class).isDirectory()) {
                return new Listing(false, Map.of());
            }
            return new Listing(true, entries);
        } catch (NoSuchFileException | NotDirectoryException e) {
            if (Files.notExists(directory) || Files.isRegularFile(directory)) {
                return new Listing(false, Map.of());
            }
            return null;
        } catch (IOException | DirectoryIteratorException e) {
            // Retry the entire scan on the next poll.
            return null;
        }
    }

    record FileState(FileTime modified, long size) {}

    record Listing(boolean present, Map<String, FileState> entries) {
        void forEachChange(Listing previous, BiConsumer<String, Boolean> onChange) {
            val names = new TreeSet<String>(IOCase.SYSTEM::checkCompareTo);
            names.addAll(previous.entries.keySet());
            names.addAll(entries.keySet());
            for (val name : names) {
                val state = entries.get(name);
                if (state == null || !state.equals(previous.entries.get(name))) {
                    onChange.accept(name, state != null);
                }
            }
        }
    }
}
