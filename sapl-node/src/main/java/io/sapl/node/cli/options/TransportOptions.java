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
package io.sapl.node.cli.options;

import picocli.CommandLine.Option;

/**
 * The transport to a remote PDP server and the format of its payloads. The
 * options exclude each other. Without any of them the transport is HTTP with
 * JSON.
 */
public class TransportOptions {

    @Option(names = "--json", description = "Use HTTP with JSON payloads (the default)")
    public boolean json;

    @Option(names = "--rsocket", description = "Use RSocket instead of HTTP, with SAPL binary payloads and a fallback to protobuf for a server that does not speak the binary format")
    public boolean rsocket;

    @Option(names = "--protobuf", description = "Use RSocket with protobuf payloads only")
    public boolean protobuf;

    @Option(names = "--binary", description = "Use RSocket with SAPL binary payloads only, without the fallback to protobuf")
    public boolean binary;

    /**
     * @return true if one of the options selects the RSocket transport
     */
    public boolean usesRsocket() {
        return rsocket || protobuf || binary;
    }

}
