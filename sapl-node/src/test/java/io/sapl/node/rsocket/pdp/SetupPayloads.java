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

import io.netty.buffer.ByteBufAllocator;
import io.rsocket.ConnectionSetupPayload;
import io.rsocket.core.DefaultConnectionSetupPayload;
import io.rsocket.frame.SetupFrameCodec;
import io.rsocket.util.EmptyPayload;
import lombok.experimental.UtilityClass;
import lombok.val;

/**
 * SETUP payloads of the tests, as rsocket-java hands them to an acceptor.
 */
@UtilityClass
class SetupPayloads {

    private static final int    KEEP_ALIVE_MILLIS   = 20_000;
    private static final int    MAX_LIFETIME_MILLIS = 90_000;
    private static final String METADATA_MIME_TYPE  = "application/binary";

    /**
     * A SETUP with the data MIME type of rsocket-java when none is configured,
     * protobuf for the node.
     */
    static ConnectionSetupPayload protobufSetup() {
        val frame = SetupFrameCodec.encode(ByteBufAllocator.DEFAULT, false, KEEP_ALIVE_MILLIS, MAX_LIFETIME_MILLIS,
                METADATA_MIME_TYPE, WireFormat.PROTOBUF_MIME_TYPE, EmptyPayload.INSTANCE);
        return new DefaultConnectionSetupPayload(frame);
    }
}
