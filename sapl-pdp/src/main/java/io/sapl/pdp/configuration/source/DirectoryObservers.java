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

import lombok.experimental.UtilityClass;
import lombok.val;
import org.apache.commons.io.monitor.FileAlterationListener;
import org.apache.commons.io.monitor.FileAlterationMonitor;
import org.apache.commons.io.monitor.FileAlterationObserver;

import java.io.FileFilter;
import java.nio.file.Path;

/**
 * Observes directories from before their first load on, so that no change during
 * that load is lost.
 */
@UtilityClass
class DirectoryObservers {

    /**
     * @param directory a directory
     * @param filter the files to observe
     * @param listener what is told about changes
     * @return an observer that compares with the files as they are now
     * @throws Exception if the directory cannot be observed
     */
    static FileAlterationObserver observe(Path directory, FileFilter filter, FileAlterationListener listener)
            throws Exception {
        val observer = FileAlterationObserver.builder().setFile(directory.toFile()).setFileFilter(filter).get();
        observer.addListener(listener);
        observer.initialize();
        return observer;
    }

    /**
     * @param monitor a monitor to start
     * @param observer what it checks
     * @throws Exception if the monitor cannot be started
     */
    static void start(FileAlterationMonitor monitor, FileAlterationObserver observer) throws Exception {
        monitor.start();
        // The start of the monitor initializes the observers it has.
        monitor.addObserver(observer);
    }
}
