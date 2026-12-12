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
package io.sapl.attributes.http;

import io.sapl.api.SaplVersion;
import io.sapl.api.model.ArrayValue;
import io.sapl.api.model.BooleanValue;
import io.sapl.api.model.NumberValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.TextValue;
import io.sapl.api.model.Value;
import io.sapl.api.model.ValueJsonMarshaller;
import io.sapl.api.shared.ValueKindNames;
import io.sapl.api.stream.EngineThreads;
import io.sapl.api.stream.Stream;
import io.sapl.api.stream.Streams;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;

import javax.net.ssl.SSLException;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Serial;
import java.net.ConnectException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.net.http.HttpTimeoutException;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;

/**
 * Synchronous HTTP and WebSocket transport for SAPL Policy
 * Information Points. Built on {@link HttpClient} and
 * {@link WebSocket} from {@code java.net.http}. It has no Reactor or
 * Spring dependency.
 * <p>
 * For request-response media types ({@code application/json} and
 * arbitrary text), the request is issued once and the response is
 * emitted as a single value, then the stream completes. Repetition is
 * the caller's concern (the attribute broker re-invokes per its
 * configured poll interval). For {@code text/event-stream}, the
 * connection is held open and SSE events are emitted as parsed values.
 * For WebSocket, incoming text frames are emitted as parsed values
 * until the session is closed.
 * <p>
 * The response body, each SSE event, and each WebSocket message are
 * capped at a configurable size. An oversized payload fails closed to
 * an error value rather than buffering without bound.
 * <p>
 * The read timeout bounds the whole answer to a one-value request, its body
 * included, the response headers of a stream of server-sent events, and the
 * handshake of a WebSocket. A stream of server-sent events and an open
 * WebSocket stay open for as long as the server and the consumer keep them.
 * <p>
 * The client checks the URL and every header itself before it hands them on,
 * so that an error value never carries a header value or more of a URL than
 * its scheme, host and port. A request names the client as its user agent
 * unless the request settings set a {@code User-Agent} header.
 */
@Slf4j
public class BlockingWebClient {

    public static final String ACCEPT_MEDIATYPE           = "accept";
    public static final String BASE_URL                   = "baseUrl";
    public static final String BODY                       = "body";
    public static final String CONTENT_MEDIATYPE          = "contentType";
    public static final String HEADERS                    = "headers";
    public static final String MAX_RESPONSE_BYTES         = "maxResponseBytes";
    public static final String PATH                       = "path";
    public static final String URL_PARAMS                 = "urlParameters";
    static final long          DEFAULT_MAX_RESPONSE_BYTES = 1_048_576L;
    // Ceiling for an in-memory response buffer, well below Integer.MAX_VALUE so the
    // +1 sentinel read can never overflow or request a multi-gigabyte allocation.
    static final long MAX_ALLOWED_RESPONSE_BYTES = 268_435_456L;

    static final String ERROR_BASE_URL_MUST_BE_TEXT                 = "The baseUrl must be a text value.";
    static final String ERROR_CONNECT_FAILED                        = "Failed to connect to the server.";
    static final String ERROR_CONNECT_TIMED_OUT                     = "Connecting to the server timed out.";
    static final String ERROR_FIELD_MUST_BE_NUMBER_WRONG_TYPE       = "%s must be a number in HTTP requestSpecification, but was: %s.";
    static final String ERROR_FIELD_MUST_BE_TEXT                    = "%s must be a text in HTTP requestSpecification, but was: %s.";
    static final String ERROR_HEADER_NAME_INVALID                   = "The header name '%s' is not valid.";
    static final String ERROR_HEADER_NAME_RESTRICTED                = "The header '%s' must not be set by the request settings.";
    static final String ERROR_HEADER_VALUE_INVALID                  = "The value of the header '%s' is not valid.";
    static final String ERROR_HTTP_RESPONSE_STATUS                  = "HTTP %d";
    static final String ERROR_MALFORMED_URI                         = "Malformed request URI: %s";
    static final String ERROR_MAX_RESPONSE_BYTES_NOT_POSITIVE       = "The maxResponseBytes must be a positive number, but was: %d.";
    static final String ERROR_NO_BASE_URL_SPECIFIED_FOR_WEB_REQUEST = "No base URL specified for web request.";
    static final String ERROR_REQUEST_FAILED                        = "The HTTP request failed.";
    static final String ERROR_REQUEST_TIMED_OUT                     = "The HTTP request timed out.";
    static final String ERROR_RESPONSE_TOO_LARGE                    = "HTTP response exceeded the configured limit of %d bytes.";
    static final String ERROR_SCHEME_NOT_HTTP                       = "The URI of an HTTP request must have the scheme http or https.";
    static final String ERROR_SCHEME_NOT_WEB_SOCKET                 = "The URI of a WebSocket must have the scheme ws or wss.";
    static final String ERROR_TLS_FAILED                            = "Failed to establish a TLS connection to the server.";
    static final String ERROR_URL_PARAMETERS_INVALID                = "The urlParameters must be an object of texts, numbers and Booleans.";
    static final String ERROR_WEB_SOCKET_BINARY_MESSAGE             = "A binary message of a WebSocket cannot be read as a value.";
    static final String ERROR_WEB_SOCKET_BODY_INVALID               = "The body of a WebSocket request must be a text, a number or a Boolean.";
    static final String ERROR_WEB_SOCKET_FAILED                     = "The WebSocket connection failed.";
    static final String ERROR_WEB_SOCKET_FRAGMENT                   = "The URI of a WebSocket must not contain a fragment.";
    static final String ERROR_WEB_SOCKET_HANDSHAKE_FAILED           = "The WebSocket handshake failed.";

    static final String USER_AGENT_PRODUCT = "SAPL";

    private static final String MEDIATYPE_APPLICATION_JSON  = "application/json";
    private static final String MEDIATYPE_TEXT_EVENT_STREAM = "text/event-stream";

    private static final String HEADER_ACCEPT       = "Accept";
    private static final String HEADER_CONTENT_TYPE = "Content-Type";
    private static final String HEADER_USER_AGENT   = "User-Agent";

    private static final Set<String> HTTP_RESTRICTED_HEADERS       = Set.of("connection", "content-length", "expect",
            "host", "transfer-encoding", "upgrade");
    private static final Set<String> WEB_SOCKET_RESTRICTED_HEADERS = Set.of("connection", "content-length", "expect",
            "host", "transfer-encoding", "upgrade", "sec-websocket-accept", "sec-websocket-extensions",
            "sec-websocket-key", "sec-websocket-protocol", "sec-websocket-version");
    private static final Set<String> METHODS_WITH_CONTENT_TYPE     = Set.of("POST", "PUT", "PATCH");
    private static final String      TOKEN_SYMBOLS                 = "!#$%&'*+-.^_`|~";

    private static final String ENGINE_VERSION_RESOURCE = "/saplversion.properties";
    private static final String ENGINE_VERSION_KEY      = "saplVersion";
    private static final String USER_AGENT              = userAgent();

    private static final Duration CONNECTION_TIMEOUT      = Duration.ofSeconds(10L);
    private static final Duration READ_TIMEOUT            = Duration.ofSeconds(30L);
    private static final long     SSE_LINE_OVERHEAD_BYTES = 6L;
    private static final int      MAX_PORT                = 65_535;

    private static final JsonNodeFactory JSON = JsonNodeFactory.instance;

    private final JsonMapper mapper;
    private final HttpClient httpClient;
    private final long       maxResponseBytes;
    private final Duration   readTimeout;

    public BlockingWebClient(JsonMapper mapper, HttpClient httpClient) {
        this(mapper, httpClient, DEFAULT_MAX_RESPONSE_BYTES);
    }

    public BlockingWebClient(JsonMapper mapper, HttpClient httpClient, long maxResponseBytes) {
        this(mapper, httpClient, maxResponseBytes, READ_TIMEOUT);
    }

    BlockingWebClient(JsonMapper mapper, HttpClient httpClient, long maxResponseBytes, Duration readTimeout) {
        this.mapper           = mapper;
        this.httpClient       = httpClient;
        this.maxResponseBytes = maxResponseBytes;
        this.readTimeout      = readTimeout;
    }

    /**
     * The URL a request with the given settings goes to, before any
     * {@code urlParameters} are appended: the {@code baseUrl} followed by the
     * {@code path}. A path that is no text counts as no path. A caller that
     * judges the destination of a request judges this URL, which is the one
     * the client sends.
     *
     * @param requestSettings the request settings
     * @return the URL, or empty when the settings hold no {@code baseUrl} that
     * is a text
     */
    public static Optional<String> requestUrl(ObjectValue requestSettings) {
        if (!(requestSettings.get(BASE_URL) instanceof TextValue(var baseUrl))) {
            return Optional.empty();
        }
        if (requestSettings.get(PATH) instanceof TextValue(var path)) {
            return Optional.of(baseUrl + path);
        }
        return Optional.of(baseUrl);
    }

    /**
     * Issues an HTTP request once and emits the response as a single
     * {@link Stream}{@code <Value>} that completes after the exchange.
     * The attribute broker re-invokes per its poll interval. The
     * response body is capped at the {@code maxResponseBytes} request
     * setting (default {@value #DEFAULT_MAX_RESPONSE_BYTES}). An
     * oversized body fails closed to an error value. Server-sent events
     * are emitted as they arrive on a held-open connection.
     * <p>
     * An answer that is not complete within the read timeout is an error
     * value, and the connection is closed. For server-sent events the read
     * timeout ends with the response headers.
     *
     * @param httpMethod the HTTP method
     * @param requestSettings the request settings
     * @return the stream of the response, or of one error value
     */
    public Stream<Value> httpRequest(String httpMethod, ObjectValue requestSettings) {
        try {
            val url         = withQuery(urlOf(requestSettings), urlParameters(requestSettings));
            val accept      = mediaType(requestSettings, ACCEPT_MEDIATYPE);
            val contentType = mediaType(requestSettings, CONTENT_MEDIATYPE);
            val body        = jsonOrDefault(requestSettings, BODY, null);
            val maxBytes    = maxResponseBytesOrDefault(requestSettings, MAX_RESPONSE_BYTES, maxResponseBytes);
            val uri         = requestUri(url);
            val method      = httpMethod.toUpperCase(Locale.ROOT);

            val headers = new ArrayList<Header>();
            addHeader(headers, HEADER_ACCEPT, accept, Set.of());
            addHttpHeaders(headers, jsonOrDefault(requestSettings, HEADERS, JSON.objectNode()));
            if (body != null && METHODS_WITH_CONTENT_TYPE.contains(method)) {
                addHeader(headers, HEADER_CONTENT_TYPE, contentType, Set.of());
            }
            nameUserAgent(headers);
            requireScheme(uri, "http", "https", ERROR_SCHEME_NOT_HTTP);

            val request = buildRequest(uri, method, headers, body);
            if (MEDIATYPE_TEXT_EVENT_STREAM.equals(accept)) {
                return openServerSentEventStream(request, maxBytes);
            }
            // One request-response then complete. The broker re-invokes per its poll
            // interval, so the PIP never loops.
            val delivered = new AtomicBoolean(false);
            return Streams.fromBlockingSource(
                    () -> delivered.compareAndSet(false, true) ? requestOneValue(request, accept, maxBytes) : null);
        } catch (RefusedRequestException e) {
            return Streams.error(e.getMessage());
        } catch (RuntimeException e) {
            return Streams.error(ERROR_REQUEST_FAILED);
        }
    }

    /**
     * Connects to a WebSocket endpoint and emits each incoming text
     * message as a {@link Value}. A binary message is an error value, and
     * the stream goes on after it. Closing the returned stream sends a
     * normal-closure to the server.
     * <p>
     * The call returns once the handshake is done, which the read timeout
     * bounds. A text, a number or a Boolean as the {@code body} is sent as
     * the first message.
     *
     * @param requestSettings the request settings
     * @return the stream of the messages, or of one error value
     */
    public Stream<Value> consumeWebSocket(ObjectValue requestSettings) {
        try {
            val url          = urlOf(requestSettings);
            val firstMessage = firstMessage(requestSettings);
            val maxBytes     = maxResponseBytesOrDefault(requestSettings, MAX_RESPONSE_BYTES, maxResponseBytes);
            val uri          = requestUri(url);

            val headers = new ArrayList<Header>();
            addWebSocketHeaders(headers, jsonOrDefault(requestSettings, HEADERS, JSON.objectNode()));
            nameUserAgent(headers);
            requireScheme(uri, "ws", "wss", ERROR_SCHEME_NOT_WEB_SOCKET);
            if (uri.getRawFragment() != null) {
                throw new RefusedRequestException(ERROR_WEB_SOCKET_FRAGMENT);
            }
            return openWebSocket(uri, headers, firstMessage, maxBytes);
        } catch (RefusedRequestException e) {
            return Streams.error(e.getMessage());
        } catch (RuntimeException e) {
            return Streams.error(ERROR_WEB_SOCKET_FAILED);
        }
    }

    private Value requestOneValue(HttpRequest request, String accept, long maxBytes) throws InterruptedException {
        val limit = new ReadTimeLimit(readTimeout);
        try {
            val response = httpClient.send(request, BodyHandlers.ofInputStream());
            // Open the body before the status check to release the connection on the error
            // branch too.
            try (val body = response.body()) {
                return readOneValue(response.statusCode(), body, accept, maxBytes);
            }
        } catch (IOException | RuntimeException e) {
            return Value.error(limit.hasExpired() ? ERROR_REQUEST_TIMED_OUT : failureOf(e, ERROR_REQUEST_FAILED));
        } catch (InterruptedException e) {
            if (limit.hasExpired()) {
                return Value.error(ERROR_REQUEST_TIMED_OUT);
            }
            throw e;
        } finally {
            limit.end();
        }
    }

    private static Value readOneValue(int statusCode, InputStream body, String accept, long maxBytes)
            throws IOException {
        if (statusCode >= 400) {
            return Value.error(ERROR_HTTP_RESPONSE_STATUS.formatted(statusCode));
        }
        // Read one byte past the limit to detect an oversized body without buffering
        // more than the cap. Clamp before +1 so the sentinel can never overflow.
        val limit = (int) Math.min(maxBytes, Integer.MAX_VALUE - 1L) + 1;
        val bytes = body.readNBytes(limit);
        if (bytes.length > maxBytes) {
            return Value.error(ERROR_RESPONSE_TOO_LARGE.formatted(maxBytes));
        }
        val text = new String(bytes, StandardCharsets.UTF_8);
        if (!MEDIATYPE_APPLICATION_JSON.equals(accept)) {
            return Value.of(text);
        }
        if (text.isBlank()) {
            return Value.UNDEFINED;
        }
        return ValueJsonMarshaller.json(text);
    }

    private HttpResponse<InputStream> awaitResponseHeaders(HttpRequest request)
            throws IOException, InterruptedException {
        val limit = new ReadTimeLimit(readTimeout);
        try {
            return httpClient.send(request, BodyHandlers.ofInputStream());
        } catch (IOException | InterruptedException e) {
            if (limit.hasExpired()) {
                val timedOut = new HttpTimeoutException(ERROR_REQUEST_TIMED_OUT);
                timedOut.initCause(e);
                throw timedOut;
            }
            throw e;
        } finally {
            limit.end();
        }
    }

    private Stream<Value> openServerSentEventStream(HttpRequest request, long maxBytes) {
        return Streams.fromCallback((emit, complete) -> {
            val stopped = new AtomicBoolean(false);
            val bodyRef = new AtomicReference<InputStream>();
            val thread  = EngineThreads.startVirtual(() -> {
                            try {
                                val response = awaitResponseHeaders(request);
                                // Open the body before the status check to release the connection on the error
                                // branch too.
                                try (val body = response.body()) {
                                    if (response.statusCode() >= 400) {
                                        emit.accept(Value
                                                .error(ERROR_HTTP_RESPONSE_STATUS.formatted(response.statusCode())));
                                        return;
                                    }
                                    bodyRef.set(body);
                                    pumpServerSentEvents(body, emit, stopped, maxBytes);
                                }
                            } catch (IOException | RuntimeException e) {
                                emit.accept(Value.error(failureOf(e, ERROR_REQUEST_FAILED)));
                            } catch (InterruptedException e) {
                                Thread.currentThread().interrupt();
                            } finally {
                                complete.run();
                            }
                        });
            return () -> {
                stopped.set(true);
                thread.interrupt();
                val body = bodyRef.get();
                if (body != null) {
                    try {
                        body.close();
                    } catch (IOException ignored) {
                        // Closing the aborted stream is best-effort. Nothing to recover.
                    }
                }
            };
        });
    }

    /**
     * Reads the SSE body one line at a time, enforcing {@code maxBytes}
     * while scanning for a line terminator so a single newline-free
     * payload cannot exhaust the heap. Line terminators ({@code \n},
     * {@code \r}, {@code \r\n}) are recognized and stripped, matching the
     * previous line-stream behavior. A trailing un-terminated line is
     * still dispatched at end of stream. The cap is enforced in UTF-8
     * bytes across the emitted event data. Individual raw lines are
     * also bounded while being read so a newline-free payload cannot
     * exhaust memory. Once a cap is crossed the read is aborted before any further
     * bytes are buffered.
     */
    private void pumpServerSentEvents(InputStream body, Consumer<Value> emit, AtomicBoolean stopped, long maxBytes)
            throws IOException {
        val reader = new BufferedReader(new InputStreamReader(body, StandardCharsets.UTF_8));
        val data   = new ServerSentEventData();
        val line   = new StringBuilder();
        while (!stopped.get()) {
            val terminated = readLine(reader, line, maxBytes, emit, stopped);
            if (stopped.get()) {
                return;
            }
            if (!terminated && line.isEmpty()) {
                break;
            }
            consumeLine(line.toString(), data, emit, stopped, maxBytes);
            line.setLength(0);
        }
        if (!stopped.get()) {
            flushEvent(data, emit);
        }
    }

    /**
     * Reads a single line into {@code line}, treating {@code \n},
     * {@code \r} and {@code \r\n} as terminators and bounding the raw
     * line being read against {@code maxBytes}. Returns
     * {@code true} if a terminator was consumed, {@code false} at end of
     * stream. Emits the too-large error and sets {@code stopped} the
     * moment the cap is crossed, before reading on.
     */
    private boolean readLine(BufferedReader reader, StringBuilder line, long maxBytes, Consumer<Value> emit,
            AtomicBoolean stopped) throws IOException {
        long lineBytes = 0L;
        int  read;
        while ((read = reader.read()) != -1) {
            val c = (char) read;
            if (c == '\n') {
                return true;
            }
            if (c == '\r') {
                reader.mark(1);
                if (reader.read() != '\n') {
                    reader.reset();
                }
                return true;
            }
            line.append(c);
            lineBytes += charUtf8ByteLength(c);
            if (lineBytes > maxBytes + SSE_LINE_OVERHEAD_BYTES) {
                emit.accept(Value.error(ERROR_RESPONSE_TOO_LARGE.formatted(maxBytes)));
                stopped.set(true);
                return false;
            }
        }
        return false;
    }

    private void consumeLine(String line, ServerSentEventData data, Consumer<Value> emit, AtomicBoolean stopped,
            long maxBytes) {
        if (line.isEmpty()) {
            flushEvent(data, emit);
        } else if (line.startsWith("data:") && !data.appendDataLine(line, maxBytes)) {
            emit.accept(Value.error(ERROR_RESPONSE_TOO_LARGE.formatted(maxBytes)));
            stopped.set(true);
        }
    }

    private void flushEvent(ServerSentEventData data, Consumer<Value> emit) {
        if (!data.isEmpty()) {
            emit.accept(ValueJsonMarshaller.json(data.payload()));
            data.clear();
        }
    }

    private Stream<Value> openWebSocket(URI uri, List<Header> headers, String firstMessage, long maxBytes) {
        return Streams.fromCallback((emit, complete) -> {
            val builder = httpClient.newWebSocketBuilder().connectTimeout(readTimeout);
            headers.forEach(header -> builder.header(header.name(), header.value()));

            val listener = new WebSocketListener(new StringBuilder(), emit, complete, maxBytes);
            val wsRef    = new AtomicReference<WebSocket>();
            try {
                val future = builder.buildAsync(uri, listener).toCompletableFuture();
                val ws     = future.get();
                wsRef.set(ws);
                if (firstMessage != null) {
                    ws.sendText(firstMessage, true);
                }
            } catch (ExecutionException e) {
                emit.accept(Value.error(failureOf(e.getCause(), ERROR_WEB_SOCKET_HANDSHAKE_FAILED)));
                complete.run();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                complete.run();
            }

            return () -> {
                val ws = wsRef.get();
                if (ws != null && !ws.isOutputClosed()) {
                    ws.sendClose(WebSocket.NORMAL_CLOSURE, "client-close");
                }
            };
        });
    }

    private static String urlOf(ObjectValue requestSettings) {
        return requestUrl(requestSettings).orElseThrow(
                () -> new RefusedRequestException(requestSettings.containsKey(BASE_URL) ? ERROR_BASE_URL_MUST_BE_TEXT
                        : ERROR_NO_BASE_URL_SPECIFIED_FOR_WEB_REQUEST));
    }

    private Map<String, String> urlParameters(ObjectValue requestSettings) {
        if (!requestSettings.containsKey(URL_PARAMS)) {
            return Map.of();
        }
        if (!(requestSettings.get(URL_PARAMS) instanceof ObjectValue parameters)
                || !parameters.values().stream().allMatch(value -> value instanceof TextValue
                        || value instanceof NumberValue || value instanceof BooleanValue)) {
            throw new RefusedRequestException(ERROR_URL_PARAMETERS_INVALID);
        }
        return mapper.convertValue(ValueJsonMarshaller.toJsonNode(parameters),
                new TypeReference<Map<String, String>>() {});
    }

    private static String withQuery(String url, Map<String, String> queryParams) {
        if (queryParams.isEmpty()) {
            return url;
        }
        val sb = new StringBuilder(url);
        sb.append(url.contains("?") ? '&' : '?');
        var first = true;
        for (val entry : queryParams.entrySet()) {
            if (!first) {
                sb.append('&');
            }
            sb.append(URLEncoder.encode(entry.getKey(), StandardCharsets.UTF_8));
            sb.append('=');
            sb.append(URLEncoder.encode(entry.getValue(), StandardCharsets.UTF_8));
            first = false;
        }
        return sb.toString();
    }

    private static URI requestUri(String url) {
        // The query string and any userinfo can carry secrets (e.g. the Traccar
        // token). Never let them reach the ErrorValue, report, or logs.
        return parsedUri(url).filter(uri -> uri.getHost() != null && uri.getPort() <= MAX_PORT)
                .orElseThrow(() -> new RefusedRequestException(ERROR_MALFORMED_URI.formatted(redactSecrets(url))));
    }

    private static Optional<URI> parsedUri(String url) {
        try {
            return Optional.of(URI.create(url));
        } catch (IllegalArgumentException e) {
            // The message of the failure repeats the URL, so it is not kept.
            return Optional.empty();
        }
    }

    private static String redactSecrets(String uri) {
        // None of userinfo, path, query, or fragment is safe to surface, so the URI is
        // reduced structurally to scheme + host[:port] with everything else redacted.
        val schemeEnd = uri.indexOf("://");
        if (schemeEnd < 0) {
            val colon = uri.indexOf(':');
            return colon >= 0 ? uri.substring(0, colon + 1) + "<redacted>" : "<redacted>";
        }
        val authorityStart = schemeEnd + 3;
        var authorityEnd   = authorityStart;
        while (authorityEnd < uri.length()) {
            val c = uri.charAt(authorityEnd);
            if (c == '/' || c == '?' || c == '#') {
                break;
            }
            authorityEnd++;
        }
        val authority = uri.substring(authorityStart, authorityEnd);
        val at        = authority.lastIndexOf('@');
        val hostPort  = at >= 0 ? authority.substring(at + 1) : authority;
        val prefix    = uri.substring(0, authorityStart) + (at >= 0 ? "<redacted>@" : "") + hostPort;
        return authorityEnd < uri.length() ? prefix + "/<redacted>" : prefix;
    }

    private static void requireScheme(URI uri, String plain, String secure, String error) {
        val scheme = uri.getScheme();
        if (!plain.equalsIgnoreCase(scheme) && !secure.equalsIgnoreCase(scheme)) {
            throw new RefusedRequestException(error);
        }
    }

    private static HttpRequest buildRequest(URI uri, String method, List<Header> headers, JsonNode body) {
        val builder = HttpRequest.newBuilder().uri(uri);
        headers.forEach(header -> builder.header(header.name(), header.value()));
        return switch (method) {
        case "GET"    -> builder.GET().build();
        case "DELETE" -> builder.DELETE().build();
        case "POST"   -> builder.POST(bodyPublisher(body)).build();
        case "PUT"    -> builder.PUT(bodyPublisher(body)).build();
        default       -> builder.method(method, bodyPublisher(body)).build();
        };
    }

    private static HttpRequest.BodyPublisher bodyPublisher(JsonNode body) {
        if (body == null) {
            return BodyPublishers.noBody();
        }
        if (body.isString()) {
            return BodyPublishers.ofString(body.asString());
        }
        return BodyPublishers.ofString(body.toString());
    }

    private static void addHttpHeaders(List<Header> target, JsonNode headers) {
        for (val field : headers.properties()) {
            val name  = field.getKey();
            val value = field.getValue();
            if (value.isArray()) {
                for (val element : value) {
                    addHeader(target, name, elementText(name, element), HTTP_RESTRICTED_HEADERS);
                }
            } else if (value.isString()) {
                addHeader(target, name, value.asString(), HTTP_RESTRICTED_HEADERS);
            } else {
                addHeader(target, name, value.toString(), HTTP_RESTRICTED_HEADERS);
            }
        }
    }

    private static void addWebSocketHeaders(List<Header> target, JsonNode headers) {
        for (val field : headers.properties()) {
            val name  = field.getKey();
            val value = field.getValue();
            if (value.isString()) {
                addHeader(target, name, value.asString(), WEB_SOCKET_RESTRICTED_HEADERS);
            } else if (value.isArray()) {
                for (val element : value) {
                    addHeader(target, name, elementText(name, element), WEB_SOCKET_RESTRICTED_HEADERS);
                }
            }
        }
    }

    private static String elementText(String name, JsonNode element) {
        if (element.isArray() || element.isObject()) {
            throw new RefusedRequestException(ERROR_HEADER_VALUE_INVALID.formatted(name));
        }
        return element.asString();
    }

    /**
     * Adds one header after checking it by the rules the HTTP client applies
     * itself. A message names the header, never its value, which may be a
     * secret.
     */
    private static void addHeader(List<Header> target, String name, String value, Set<String> restricted) {
        if (!isToken(name)) {
            throw new RefusedRequestException(ERROR_HEADER_NAME_INVALID.formatted(name));
        }
        if (restricted.contains(name.toLowerCase(Locale.ROOT))) {
            throw new RefusedRequestException(ERROR_HEADER_NAME_RESTRICTED.formatted(name));
        }
        if (!isHeaderValue(value)) {
            throw new RefusedRequestException(ERROR_HEADER_VALUE_INVALID.formatted(name));
        }
        target.add(new Header(name, value));
    }

    // A header name and the version of a product are tokens of HTTP.
    private static boolean isToken(String name) {
        return !name.isEmpty() && name.chars().allMatch(BlockingWebClient::isTokenCharacter);
    }

    private static boolean isTokenCharacter(int c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                || TOKEN_SYMBOLS.indexOf(c) >= 0;
    }

    // A character up to U+00FF is sent as one byte. Of the control characters only
    // the tab is part of a value.
    private static boolean isHeaderValue(String value) {
        return value.chars().allMatch(c -> c == ' ' || c == '\t' || (c > ' ' && c <= 0xFF && c != 0x7F));
    }

    private static void nameUserAgent(List<Header> headers) {
        if (headers.stream().noneMatch(header -> HEADER_USER_AGENT.equalsIgnoreCase(header.name()))) {
            headers.add(new Header(HEADER_USER_AGENT, USER_AGENT));
        }
    }

    /**
     * The product name, followed by the version of the engine when the
     * engine tells it on the classpath and the version can stand in a header.
     */
    private static String userAgent() {
        try (val in = BlockingWebClient.class.getResourceAsStream(ENGINE_VERSION_RESOURCE)) {
            if (in != null) {
                val properties = new Properties();
                properties.load(in);
                val version = properties.getProperty(ENGINE_VERSION_KEY, "");
                if (isToken(version)) {
                    return USER_AGENT_PRODUCT + "/" + version;
                }
            }
        } catch (IOException | IllegalArgumentException e) {
            // A version that cannot be read is a version that is not known.
        }
        return USER_AGENT_PRODUCT;
    }

    private static String mediaType(ObjectValue requestSettings, String fieldName) {
        val value = requestSettings.get(fieldName);
        if (value == null) {
            return MEDIATYPE_APPLICATION_JSON;
        }
        if (value instanceof ObjectValue || value instanceof ArrayValue) {
            throw new RefusedRequestException(ERROR_FIELD_MUST_BE_TEXT.formatted(fieldName, ValueKindNames.of(value)));
        }
        return ValueJsonMarshaller.toJsonNode(value).asString();
    }

    private static String firstMessage(ObjectValue requestSettings) {
        val body = jsonOrDefault(requestSettings, BODY, null);
        if (body == null) {
            return null;
        }
        if (body.isArray() || body.isObject()) {
            throw new RefusedRequestException(ERROR_WEB_SOCKET_BODY_INVALID);
        }
        return body.asString();
    }

    private static JsonNode jsonOrDefault(ObjectValue requestSettings, String fieldName, JsonNode defaultValue) {
        if (!requestSettings.containsKey(fieldName)) {
            return defaultValue;
        }
        return ValueJsonMarshaller.toJsonNode(requestSettings.get(fieldName));
    }

    private static long maxResponseBytesOrDefault(ObjectValue requestSettings, String fieldName, long defaultValue) {
        val value = requestSettings.get(fieldName);
        if (value == null) {
            return defaultValue;
        }
        if (value instanceof NumberValue(var n)) {
            val requested = n.longValue();
            if (requested <= 0L) {
                throw new RefusedRequestException(ERROR_MAX_RESPONSE_BYTES_NOT_POSITIVE.formatted(requested));
            }
            return Math.min(requested, MAX_ALLOWED_RESPONSE_BYTES);
        }
        throw new RefusedRequestException(
                ERROR_FIELD_MUST_BE_NUMBER_WRONG_TYPE.formatted(fieldName, ValueKindNames.of(value)));
    }

    /**
     * The message for a failure of the transport. It never carries a text of
     * the failure itself, which may name the URL of the request.
     */
    private static String failureOf(Throwable failure, String otherwise) {
        for (var cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof HttpConnectTimeoutException) {
                return ERROR_CONNECT_TIMED_OUT;
            }
            if (cause instanceof HttpTimeoutException) {
                return ERROR_REQUEST_TIMED_OUT;
            }
            if (cause instanceof ConnectException) {
                return ERROR_CONNECT_FAILED;
            }
            if (cause instanceof SSLException) {
                return ERROR_TLS_FAILED;
            }
        }
        return otherwise;
    }

    private static long utf8ByteLength(CharSequence text) {
        long bytes = 0L;
        for (int i = 0; i < text.length(); i++) {
            bytes += charUtf8ByteLength(text.charAt(i));
        }
        return bytes;
    }

    /**
     * UTF-8 byte length contributed by a single UTF-16 code unit. A
     * surrogate counts as two bytes so that a high plus low surrogate
     * pair sums to the four bytes of the encoded code point.
     */
    private static int charUtf8ByteLength(char c) {
        if (c < 0x80) {
            return 1;
        }
        if (c < 0x800 || Character.isSurrogate(c)) {
            return 2;
        }
        return 3;
    }

    /**
     * Static factory intended for production wiring outside of tests.
     */
    public static BlockingWebClient withDefaults(JsonMapper mapper) {
        val client = HttpClient.newBuilder().connectTimeout(CONNECTION_TIMEOUT).build();
        return new BlockingWebClient(mapper, client);
    }

    /**
     * Listener that accumulates partial text frames into a single
     * payload and emits a parsed {@link Value} when the frame is
     * complete.
     */
    @RequiredArgsConstructor
    private static final class WebSocketListener implements WebSocket.Listener {
        private final StringBuilder   accumulator;
        private final Consumer<Value> emit;
        private final Runnable        complete;
        private final long            maxBytes;
        private long                  accumulatedBytes;

        @Override
        public void onOpen(WebSocket webSocket) {
            webSocket.request(1L);
        }

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            val dataBytes = utf8ByteLength(data);
            if (dataBytes > maxBytes - accumulatedBytes) {
                emit.accept(Value.error(ERROR_RESPONSE_TOO_LARGE.formatted(maxBytes)));
                accumulator.setLength(0);
                accumulatedBytes = 0L;
                complete.run();
                webSocket.abort();
                return null;
            }
            accumulator.append(data);
            accumulatedBytes += dataBytes;
            if (last) {
                emit.accept(ValueJsonMarshaller.json(accumulator.toString()));
                accumulator.setLength(0);
                accumulatedBytes = 0L;
            }
            webSocket.request(1L);
            return null;
        }

        @Override
        public CompletionStage<?> onBinary(WebSocket webSocket, ByteBuffer data, boolean last) {
            if (last) {
                emit.accept(Value.error(ERROR_WEB_SOCKET_BINARY_MESSAGE));
            }
            webSocket.request(1L);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
            complete.run();
            return null;
        }

        @Override
        public void onError(WebSocket webSocket, Throwable error) {
            emit.accept(Value.error(ERROR_WEB_SOCKET_FAILED));
            complete.run();
        }
    }

    private record Header(String name, String value) {}

    /**
     * A request the client does not send, with the message that tells why.
     */
    private static final class RefusedRequestException extends RuntimeException {
        @Serial
        private static final long serialVersionUID = SaplVersion.VERSION_UID;

        RefusedRequestException(String message) {
            super(message);
        }
    }

    /**
     * The time the thread that creates the limit has for what it does until
     * it ends the limit. When the time is over, the limit interrupts the
     * thread, which makes the HTTP client give up the exchange and close its
     * connection.
     */
    private static final class ReadTimeLimit {
        private final ReentrantLock lock    = new ReentrantLock();
        private final Thread        limited = Thread.currentThread();
        private final Thread        timer;
        private boolean             expired;
        private boolean             ended;

        ReadTimeLimit(Duration readTimeout) {
            timer = EngineThreads.startVirtual(() -> expireAfter(readTimeout));
        }

        boolean hasExpired() {
            lock.lock();
            try {
                return expired;
            } finally {
                lock.unlock();
            }
        }

        /**
         * Ends the limit. From here on the limit interrupts nothing, and an
         * interrupt it has sent no longer stands.
         */
        void end() {
            lock.lock();
            try {
                ended = true;
                if (expired) {
                    Thread.interrupted();
                }
            } finally {
                lock.unlock();
            }
            timer.interrupt();
        }

        private void expireAfter(Duration readTimeout) {
            try {
                Thread.sleep(readTimeout);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            lock.lock();
            try {
                if (!ended) {
                    expired = true;
                    limited.interrupt();
                }
            } finally {
                lock.unlock();
            }
        }
    }

    private static final class ServerSentEventData {
        private final StringBuilder data = new StringBuilder();
        private long                bytes;

        boolean appendDataLine(String line, long maxBytes) {
            val value      = line.substring(5).stripLeading();
            val valueBytes = utf8ByteLength(value);
            val extraBytes = valueBytes + (data.isEmpty() ? 0L : 1L);
            if (extraBytes > maxBytes - bytes) {
                return false;
            }
            if (!data.isEmpty()) {
                data.append('\n');
            }
            data.append(value);
            bytes += extraBytes;
            return true;
        }

        boolean isEmpty() {
            return data.isEmpty();
        }

        String payload() {
            return data.toString();
        }

        void clear() {
            data.setLength(0);
            bytes = 0L;
        }
    }
}
