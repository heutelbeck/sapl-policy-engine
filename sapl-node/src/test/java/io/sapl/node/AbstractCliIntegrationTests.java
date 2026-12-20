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
package io.sapl.node;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.util.ContextInitializer;
import ch.qos.logback.core.joran.spi.JoranException;

import lombok.val;

abstract class AbstractCliIntegrationTests {

    static final String SUBSCRIPTION_JSON = "{\"subject\":\"alice\",\"action\":\"read\",\"resource\":\"document\"}";

    private PrintStream           originalOut;
    private PrintStream           originalErr;
    private ByteArrayOutputStream capturedOut;
    private ByteArrayOutputStream capturedErr;

    @BeforeEach
    void captureStdout() {
        originalOut = System.out;
        capturedOut = new ByteArrayOutputStream();
        System.setOut(new PrintStream(capturedOut, true, StandardCharsets.UTF_8));
        originalErr = System.err;
        capturedErr = new ByteArrayOutputStream();
        System.setErr(new PrintStream(capturedErr, true, StandardCharsets.UTF_8));
    }

    @AfterEach
    void restoreStdout() throws JoranException {
        System.setOut(originalOut);
        System.setErr(originalErr);
        restoreTestLogging();
    }

    /**
     * The command line entry point replaces the logging configuration with its
     * console output. Reloading the test configuration keeps later tests silent.
     */
    static void restoreTestLogging() throws JoranException {
        val context = (LoggerContext) LoggerFactory.getILoggerFactory();
        context.reset();
        new ContextInitializer(context).autoConfig();
    }

    String capturedOutput() {
        return capturedOut.toString(StandardCharsets.UTF_8).trim();
    }

    String capturedError() {
        return capturedErr.toString(StandardCharsets.UTF_8).trim();
    }

    int capturedSize() {
        return capturedOut.size();
    }

}
