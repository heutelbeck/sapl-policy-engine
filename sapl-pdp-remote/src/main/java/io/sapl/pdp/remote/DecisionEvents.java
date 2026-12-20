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
package io.sapl.pdp.remote;

import static java.nio.ByteBuffer.wrap;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.springframework.http.MediaType.TEXT_EVENT_STREAM;
import static reactor.core.publisher.Flux.empty;
import static reactor.core.publisher.Flux.error;
import static reactor.core.publisher.Flux.generate;

import java.io.ByteArrayOutputStream;
import java.nio.charset.CharacterCodingException;
import java.util.Arrays;

import org.springframework.core.codec.DecodingException;
import org.springframework.http.ResponseEntity;
import org.springframework.http.codec.ServerSentEvent;

import lombok.val;
import reactor.core.publisher.Flux;
import tools.jackson.databind.ObjectReader;

/** Reads complete events on demand. A partial event at EOF cannot carry a decision. */
final class DecisionEvents<T> {
    static final String         ERROR_EVENT_SIZE    = "The event exceeds the decision size limit.";
    static final String         ERROR_MEDIA_TYPE    = "The decision response must be an event stream.";
    static final String         ERROR_NULL_DECISION = "The decision event must not contain JSON null.";
    static final String         ERROR_UTF8          = "The decision event is not valid UTF-8.";
    private static final int    MAX_EVENT_BYTES     = 256 * 1024;
    private static final byte[] BYTE_ORDER_MARK     = "\uFEFF".getBytes(UTF_8);

    private final ObjectReader          reader;
    private final ByteArrayOutputStream event     = new ByteArrayOutputStream();
    private boolean                     atStart   = true;
    private int                         eventBytes;
    private boolean                     afterCarriageReturn;
    private boolean                     lineEmpty = true;

    DecisionEvents(ObjectReader reader) {
        this.reader = reader;
    }

    Flux<ServerSentEvent<T>> read(ResponseEntity<Flux<byte[]>> response) {
        val media = response.getHeaders().getContentType();
        val body  = response.getBody();
        if (body == null) {
            return empty();
        }
        if (media == null || !TEXT_EVENT_STREAM.equalsTypeAndSubtype(media)) {
            return body.next().flatMapMany(ignored -> error(new DecodingException(ERROR_MEDIA_TYPE)));
        }
        return body.concatMap(this::events, 1);
    }

    private Flux<ServerSentEvent<T>> events(byte[] bytes) {
        val chunk = wrap(bytes);
        return generate(sink -> {
            while (chunk.hasRemaining()) {
                if (endsEvent(chunk.get())) {
                    sink.next(decode());
                    event.reset();
                    eventBytes = 0;
                    return;
                }
            }
            sink.complete();
        });
    }

    private boolean endsEvent(byte next) {
        val skip = afterCarriageReturn && next == '\n';
        afterCarriageReturn = next == '\r';
        if (skip) {
            return false;
        }
        if (++eventBytes > MAX_EVENT_BYTES) {
            throw new DecodingException(ERROR_EVENT_SIZE);
        }
        val end = afterCarriageReturn || next == '\n';
        event.write(end ? '\n' : next);
        // A mark can span chunks and counts towards the limit even on an otherwise empty line.
        if (atStart && (end || event.size() == BYTE_ORDER_MARK.length)) {
            atStart = false;
            if (Arrays.equals(event.toByteArray(), BYTE_ORDER_MARK)) {
                event.reset();
                lineEmpty = true;
                return false;
            }
        }
        val complete = end && lineEmpty;
        lineEmpty = end;
        return complete;
    }

    private ServerSentEvent<T> decode() {
        try {
            val text = UTF_8.newDecoder().decode(wrap(event.toByteArray())).toString();
            val data = new StringBuilder();
            text.lines().filter(line -> line.startsWith("data:"))
                    .forEach(line -> data.append(line, line.startsWith("data: ") ? 6 : 5, line.length()).append('\n'));
            val result = ServerSentEvent.<T>builder();
            if (!data.isEmpty()) {
                val decision = reader.<T>readValue(data.toString());
                if (decision == null) {
                    throw new DecodingException(ERROR_NULL_DECISION);
                }
                result.data(decision);
            }
            return result.build();
        } catch (CharacterCodingException e) {
            throw new DecodingException(ERROR_UTF8, e);
        }
    }
}
