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

import static com.github.valfirst.slf4jtest.TestLoggerFactory.getTestLogger;
import static java.util.concurrent.TimeUnit.SECONDS;
import static java.util.stream.Collectors.toSet;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Isolated;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.slf4j.event.Level;

import io.sapl.pdp.configuration.bundle.BundleBuilder;
import io.sapl.pdp.configuration.bundle.BundleSecurityPolicy;
import io.sapl.pdp.configuration.source.PDPConfigurationSource.ConfigurationEvent;
import io.sapl.pdp.configuration.source.PDPConfigurationSource.ConfigurationEvent.ConfigurationRemoved;
import io.sapl.pdp.configuration.source.PDPConfigurationSource.ConfigurationEvent.NewConfiguration;
import lombok.val;

@Isolated
@Timeout(15)
@DisplayName("Directory monitoring and configuration delivery")
class DirectoryLifecycleTests {

    private enum Layout {
        SINGLE,
        MULTIPLE,
        ROOT,
        BUNDLES
    }

    @TempDir
    Path root;

    private PDPConfigurationSource prepare(Layout layout) throws IOException {
        return switch (layout) {
        case SINGLE   -> {
            Files.writeString(root.resolve("pdp.json"), "{}");
            yield new DirectoryPDPConfigurationSource(root);
        }
        case MULTIPLE -> {
            Files.createDirectory(root.resolve("tenant"));
            yield new MultiDirectoryPDPConfigurationSource(root);
        }
        case ROOT     -> new MultiDirectoryPDPConfigurationSource(root, true);
        case BUNDLES  -> {
            BundleBuilder.create().withPdpJson("{}").writeTo(root.resolve("tenant.saplbundle"));
            yield new BundlePDPConfigurationSource(root,
                    BundleSecurityPolicy.builder().disableSignatureVerification().build());
        }
        };
    }

    @EnumSource
    @ParameterizedTest(name = "{0}")
    @DisplayName("A failed initial delivery logs one warning without the configuration")
    void whenSubscriberThrowsThenWarningIdentifiesOnlyThePdpEventKindAndFailure(Layout layout) throws Exception {
        val pdpId = switch (layout) {
        case SINGLE, ROOT      -> "default";
        case MULTIPLE, BUNDLES -> "tenant";
        };
        try (val source = prepare(layout)) {
            val logger = getTestLogger(source.getClass());
            logger.clear();
            val subscriber = new ThrowingSubscriber(new IllegalStateException("Rejected."));

            source.subscribe(subscriber);

            assertThat(logger.getLoggingEvents()).filteredOn(event -> event.getLevel() == Level.WARN)
                    .containsExactly(subscriber.warning(pdpId, "NewConfiguration"));
        }
    }

    @EnumSource
    @ParameterizedTest(name = "{0}")
    @DisplayName("Closing on the first delivery starts no monitoring")
    void whenClosedOnFirstDeliveryThenNoMonitorRemains(Layout layout) throws Exception {
        val before = monitors();
        try (val source = prepare(layout)) {
            source.subscribe(event -> ThrowingSubscriber.unchecked(() -> {
                source.close();
                return null;
            }));
            val interrupted = Thread.interrupted();
            assertThat(source.isClosed()).isTrue();
            assertThat(monitors()).isSubsetOf(before);
            assertThat(interrupted).isFalse();
        }
    }

    private static Set<Thread> monitors() {
        return Thread.getAllStackTraces().keySet().stream()
                .filter(thread -> thread.isAlive() && DirectoryMonitor.THREAD_NAME.equals(thread.getName()))
                .collect(toSet());
    }

    @Test
    @DisplayName("Closing an unused bundle source leaves the caller uninterrupted")
    void whenClosedBeforeSubscriptionThenCallerCanContinue() throws Exception {
        val source = prepare(Layout.BUNDLES);
        source.close();
        assertThat(Thread.interrupted()).isFalse();
    }

    @Test
    @DisplayName("A missing directory is removed once and restored with a single complete delivery")
    void whenDirectoryReturnsThenDeliverOnce() throws Exception {
        val live = Files.createDirectory(root.resolve("live"));
        Files.writeString(live.resolve("pdp.json"), "{}");
        Files.writeString(live.resolve("policy.sapl"), "policy \"access\" permit");
        val events = new LinkedBlockingQueue<ConfigurationEvent>();
        try (val source = new DirectoryPDPConfigurationSource(live)) {
            source.subscribe(events::add);
            val initial = events.remove();
            assertThat(initial).isInstanceOf(NewConfiguration.class);
            val moved = Files.move(live, root.resolve("old"));
            assertThat(events.poll(4, SECONDS)).isEqualTo(new ConfigurationRemoved("default"));
            assertThat(events.poll(1, SECONDS)).isNull();
            Files.move(moved, live);
            assertThat(events.poll(4, SECONDS)).isEqualTo(initial);
            assertThat(events.poll(1, SECONDS)).isNull();
        }
    }

    @ParameterizedTest(name = "{0}")
    @DisplayName("An unavailable directory listing preserves the last configuration")
    @EnumSource(value = Layout.class, names = { "SINGLE", "MULTIPLE", "BUNDLES" })
    void whenDirectoryListingFailsThenNoRemovalOrReload(Layout layout) throws Exception {
        assumeTrue(root.getFileSystem().supportedFileAttributeViews().contains("posix"));
        val permissions = Files.getPosixFilePermissions(root);
        val events      = new LinkedBlockingQueue<ConfigurationEvent>();
        try (val source = prepare(layout)) {
            source.subscribe(events::add);
            assertThat(events.remove()).isInstanceOf(NewConfiguration.class);
            try {
                Files.setPosixFilePermissions(root, PosixFilePermissions.fromString("--x------"));
                assumeFalse(Files.isReadable(root));
                assertThat(events.poll(2, SECONDS)).isNull();
            } finally {
                Files.setPosixFilePermissions(root, permissions);
            }
            assertThat(events.poll(1, SECONDS)).isNull();
        }
    }

    @Test
    @DisplayName("A tenant recreated between parent scans returns with its new policy")
    void whenTenantReturnsBeforeParentResumesThenReloadIt() throws Exception {
        val tenant  = Files.createDirectory(root.resolve("tenant"));
        val policy  = "policy \"access\" deny";
        val blocked = new CountDownLatch(1);
        val resume  = new CountDownLatch(1);
        val events  = new LinkedBlockingQueue<ConfigurationEvent>();
        try (val source = new MultiDirectoryPDPConfigurationSource(root)) {
            source.subscribe(event -> {
                if (event instanceof NewConfiguration(var configuration) && "other".equals(configuration.pdpId())) {
                    blocked.countDown();
                    ThrowingSubscriber.unchecked(() -> resume.await(8, SECONDS));
                } else {
                    events.add(event);
                }
            });
            assertThat(events.remove()).isInstanceOf(NewConfiguration.class);
            Files.createDirectory(root.resolve("other"));
            try {
                assertThat(blocked.await(4, SECONDS)).isTrue();
                Files.delete(tenant);
                assertThat(events.poll(4, SECONDS)).isEqualTo(new ConfigurationRemoved("tenant"));
                Files.createDirectory(tenant);
                Files.writeString(tenant.resolve("policy.sapl"), policy);
            } finally {
                resume.countDown();
            }
            assertThat(events.poll(4, SECONDS)).isInstanceOfSatisfying(NewConfiguration.class,
                    event -> assertThat(event.configuration().saplDocuments()).containsExactly(policy));
        }
    }
}
