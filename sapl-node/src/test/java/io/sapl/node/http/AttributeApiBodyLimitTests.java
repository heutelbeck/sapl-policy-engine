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
package io.sapl.node.http;

import static io.sapl.node.http.ProblemDetailAssertions.assertProblemDetail;
import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.Socket;
import java.time.Duration;
import java.util.HashMap;
import java.util.Locale;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.annotation.DirtiesContext;

import lombok.val;

@DirtiesContext
@DisplayName("The default body limit of the Attribute API")
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class AttributeApiBodyLimitTests extends ApiSwitchTestSupport {

    private static final int      LIMIT        = 1024 * 1024;
    private static final String   COUNT        = "/api/attributes/volatile/count";
    private static final String   CRLF         = "\r\n";
    private static final String   WRITE        = "/api/attributes/volatile/write";
    private static final Duration ANSWER_WAIT  = Duration.ofSeconds(10);
    private static final String   WRITE_PREFIX = """
            {"operations": [{"name": "%s", "value": \"""";
    private static final String   WRITE_SUFFIX = "\"}]}";

    @Test
    @DisplayName("a write of 1 MiB takes effect")
    void whenBodyAtLimitThenWritten() throws Exception {
        val response = send("POST", WRITE, writeOfSize("test.atlimit", LIMIT));

        assertThat(response.statusCode()).isEqualTo(HttpStatus.NO_CONTENT.value());
        assertThat(countOf("test.atlimit")).isEqualTo("1");
    }

    @Test
    @DisplayName("a write one byte over 1 MiB is refused with a problem detail of 413 and changes nothing")
    void whenBodyOneByteOverLimitThenRefusedAndNothingWritten() throws Exception {
        val response = send("POST", WRITE, writeOfSize("test.overlimit", LIMIT + 1));

        assertProblemDetail(response, HttpStatus.CONTENT_TOO_LARGE,
                RequestBodySizeLimitFilter.ERROR_REQUEST_BODY_TOO_LARGE.formatted(LIMIT));
        assertThat(countOf("test.overlimit")).isEqualTo("0");
    }

    @Test
    @DisplayName("a chunked write over 1 MiB is refused with a problem detail of 413 before its body ends and changes nothing")
    void whenChunkedBodyOverLimitThenRefusedBeforeItsEndAndNothingWritten() throws Exception {
        val response = new MockHttpServletResponse();
        try (val socket = new Socket("localhost", port)) {
            socket.setSoTimeout((int) ANSWER_WAIT.toMillis());
            val chunk = writeOfSize("test.chunked", LIMIT + 1).getBytes(UTF_8);
            val out   = socket.getOutputStream();
            out.write(String
                    .join(CRLF, "POST " + WRITE + " HTTP/1.1", "Host: localhost", "Content-Type: application/json",
                            "Transfer-Encoding: chunked", "", Integer.toHexString(chunk.length), "")
                    .getBytes(US_ASCII));
            out.write(chunk);
            out.write(CRLF.getBytes(US_ASCII));
            out.flush();
            // The last chunk is never sent, so only a node that stops reading
            // at the limit answers.
            readAnswer(socket.getInputStream(), response);
        }

        assertProblemDetail(response, HttpStatus.CONTENT_TOO_LARGE,
                RequestBodySizeLimitFilter.ERROR_REQUEST_BODY_TOO_LARGE.formatted(LIMIT));
        assertThat(countOf("test.chunked")).isEqualTo("0");
    }

    private String countOf(String name) throws IOException, InterruptedException {
        return send("POST", COUNT, """
                {"filter": {"name": "%s"}}""".formatted(name)).body();
    }

    private static String writeOfSize(String name, int bytes) {
        val prefix = WRITE_PREFIX.formatted(name);
        return prefix + "x".repeat(bytes - prefix.length() - WRITE_SUFFIX.length()) + WRITE_SUFFIX;
    }

    private static void readAnswer(InputStream in, MockHttpServletResponse response) throws IOException {
        val statusLine = readLine(in);
        response.setStatus(Integer.parseInt(statusLine.split(" ")[1]));
        val headers = new HashMap<String, String>();
        for (var line = readLine(in); !line.isEmpty(); line = readLine(in)) {
            val colon = line.indexOf(':');
            headers.put(line.substring(0, colon).trim().toLowerCase(Locale.ROOT), line.substring(colon + 1).trim());
        }
        response.setContentType(headers.get(HttpHeaders.CONTENT_TYPE.toLowerCase(Locale.ROOT)));
        val body = new ByteArrayOutputStream();
        if (headers.containsKey(HttpHeaders.CONTENT_LENGTH.toLowerCase(Locale.ROOT))) {
            body.write(
                    in.readNBytes(Integer.parseInt(headers.get(HttpHeaders.CONTENT_LENGTH.toLowerCase(Locale.ROOT)))));
        } else {
            for (var size = Integer.parseInt(readLine(in), 16); size > 0; size = Integer.parseInt(readLine(in), 16)) {
                body.write(in.readNBytes(size));
                readLine(in);
            }
        }
        response.getWriter().write(body.toString(UTF_8));
    }

    private static String readLine(InputStream in) throws IOException {
        val line = new ByteArrayOutputStream();
        for (var next = in.read(); next != '\n'; next = in.read()) {
            if (next == -1) {
                throw new IOException("The node closed the connection before it answered.");
            }
            if (next != '\r') {
                line.write(next);
            }
        }
        return line.toString(US_ASCII);
    }
}
