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
package io.sapl.node.http.attributes;

import java.net.URI;
import java.time.Duration;
import java.util.NoSuchElementException;

import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.ResponseEntity.HeadersBuilder;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

import io.sapl.attributes.repository.AttributeRepositoryUnavailableException;
import io.sapl.node.http.RequestBodyTooLargeException;
import lombok.val;
import lombok.extern.slf4j.Slf4j;

/**
 * Answers a refused request of the Attribute API with a problem detail of RFC
 * 9457, as {@code application/problem+json}, also for the exceptions of Spring
 * MVC. Only the problem of an address without a value has a type of its own,
 * every other problem stands for {@code about:blank}. The detail of an
 * unexpected failure names no internals.
 */
@Slf4j
@RestControllerAdvice(assignableTypes = AttributeApiController.class)
class AttributeApiExceptionHandler extends ResponseEntityExceptionHandler {

    static final String ERROR_BODY_UNREADABLE = "The body of the request cannot be read.";
    static final String ERROR_NO_INSTANCE     = "The caller gets no attribute repository instance under this name.";
    static final String ERROR_NO_VALUE        = "The address has no value.";
    static final String ERROR_UNEXPECTED      = "An unexpected error occurred.";
    static final String WARN_UNAVAILABLE      = "The attribute repository is unavailable: {}";

    /** How long a client should wait before it tries again after a 503. */
    static final Duration RETRY_AFTER = Duration.ofSeconds(5);

    private static final URI NO_INSTANCE = URI.create(AttributeApiController.PROBLEM_TYPE_NO_ATTRIBUTE_REPOSITORY);
    private static final URI NO_VALUE    = URI.create(AttributeApiController.PROBLEM_TYPE_NO_VALUE);

    /**
     * @param e why the request is invalid
     * @return {@code HTTP 400} with the reason
     */
    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<ProblemDetail> handleInvalidArgument(IllegalArgumentException e) {
        return problem(HttpStatus.BAD_REQUEST, e.getMessage()).build();
    }

    /**
     * @param e the address has no value
     * @return {@code HTTP 404} with the type that says so
     */
    @ExceptionHandler(NoSuchElementException.class)
    ResponseEntity<ProblemDetail> handleNotFound(NoSuchElementException e) {
        val noValue = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, ERROR_NO_VALUE);
        noValue.setType(NO_VALUE);
        return ResponseEntity.of(noValue).build();
    }

    /**
     * The caller gets no attribute repository instance under the name of the
     * path. The answer is the same whether the node has none of the name or the
     * PDP id of the caller may not use it.
     */
    @ExceptionHandler(NoSuchAttributeRepositoryException.class)
    ResponseEntity<ProblemDetail> handleNoInstance(NoSuchAttributeRepositoryException e) {
        val noInstance = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, ERROR_NO_INSTANCE);
        noInstance.setType(NO_INSTANCE);
        return ResponseEntity.of(noInstance).build();
    }

    /**
     * @param e the database refuses the change for its data
     * @return {@code HTTP 422} with the reason
     */
    @ExceptionHandler(TransactionRefusedException.class)
    ResponseEntity<ProblemDetail> handleRefused(TransactionRefusedException e) {
        return problem(HttpStatus.UNPROCESSABLE_CONTENT, e.getMessage()).build();
    }

    /**
     * @param e the change is too large to ever be stored
     * @return {@code HTTP 413} with the reason
     */
    @ExceptionHandler(TransactionTooLargeException.class)
    ResponseEntity<ProblemDetail> handleTooLarge(TransactionTooLargeException e) {
        return problem(HttpStatus.CONTENT_TOO_LARGE, e.getMessage()).build();
    }

    /**
     * The attribute repository cannot read or does not accept a change now.
     * Its message names no internals.
     *
     * @param e why the repository is unavailable
     * @return {@code HTTP 503} with a {@code Retry-After} header, see <a href=
     * "https://datatracker.ietf.org/doc/html/rfc9110#name-503-service-unavailable">RFC
     * 9110, 503</a>
     */
    @ExceptionHandler(AttributeRepositoryUnavailableException.class)
    ResponseEntity<ProblemDetail> handleBackendUnavailable(AttributeRepositoryUnavailableException e) {
        log.warn(WARN_UNAVAILABLE, e.getMessage());
        return problem(HttpStatus.SERVICE_UNAVAILABLE, e.getMessage())
                .header(HttpHeaders.RETRY_AFTER, String.valueOf(RETRY_AFTER.toSeconds())).build();
    }

    /**
     * Any other failure. The answer names no internals.
     *
     * @param e the failure
     * @return {@code HTTP 500} with a generic detail
     */
    @ExceptionHandler(Exception.class)
    ResponseEntity<ProblemDetail> handleUnexpected(Exception e) {
        log.error(ERROR_UNEXPECTED, e);
        return problem(HttpStatus.INTERNAL_SERVER_ERROR, ERROR_UNEXPECTED).build();
    }

    // A body that is missing or cannot be read has the detail of the node
    // instead of that of Spring MVC. A body that grows over the limit while it
    // is read answers 413 with the sentence of the limit, as one that declares
    // its size over the limit does.
    @Override
    protected @Nullable ResponseEntity<Object> handleHttpMessageNotReadable(@NonNull HttpMessageNotReadableException ex,
            @NonNull HttpHeaders headers, @NonNull HttpStatusCode status, @NonNull WebRequest request) {
        val tooLarge = RequestBodyTooLargeException.causeOf(ex);
        if (tooLarge != null) {
            return handleExceptionInternal(ex,
                    ProblemDetail.forStatusAndDetail(HttpStatus.CONTENT_TOO_LARGE, tooLarge.getMessage()), headers,
                    HttpStatus.CONTENT_TOO_LARGE, request);
        }
        return handleExceptionInternal(ex, ProblemDetail.forStatusAndDetail(status, ERROR_BODY_UNREADABLE), headers,
                status, request);
    }

    private static HeadersBuilder<?> problem(HttpStatus status, @Nullable String detail) {
        return ResponseEntity.of(ProblemDetail.forStatusAndDetail(status, detail));
    }
}
