package com.coderithm.app.common.exception;

import com.coderithm.app.common.security.SensitiveDataSanitizer;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.async.AsyncRequestTimeoutException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.io.IOException;
import java.util.List;
import java.util.Locale;

@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    private final ObjectMapper objectMapper;
    private final SensitiveDataSanitizer sanitizer;

    public GlobalExceptionHandler(ObjectMapper objectMapper, SensitiveDataSanitizer sanitizer) {
        this.objectMapper = objectMapper;
        this.sanitizer = sanitizer;
    }

    @ExceptionHandler(ResourceNotFoundException.class)
    public ResponseEntity<ApiErrorResponse> handleNotFound(ResourceNotFoundException ex,
                                                           HttpServletRequest request,
                                                           HttpServletResponse response) {
        return buildResponse(HttpStatus.NOT_FOUND, ex.getMessage(), request, response);
    }

    @ExceptionHandler(ConflictException.class)
    public ResponseEntity<ApiErrorResponse> handleConflict(ConflictException ex,
                                                           HttpServletRequest request,
                                                           HttpServletResponse response) {
        return buildResponse(HttpStatus.CONFLICT, ex.getMessage(), request, response);
    }

    @ExceptionHandler(UnauthorizedException.class)
    public ResponseEntity<ApiErrorResponse> handleUnauthorized(UnauthorizedException ex,
                                                               HttpServletRequest request,
                                                               HttpServletResponse response) {
        return buildResponse(HttpStatus.UNAUTHORIZED, ex.getMessage(), request, response);
    }

    @ExceptionHandler(ForbiddenException.class)
    public ResponseEntity<ApiErrorResponse> handleForbidden(ForbiddenException ex,
                                                            HttpServletRequest request,
                                                            HttpServletResponse response) {
        return buildResponse(HttpStatus.FORBIDDEN, ex.getMessage(), request, response);
    }

    @ExceptionHandler(BadRequestException.class)
    public ResponseEntity<ApiErrorResponse> handleBadRequest(BadRequestException ex,
                                                             HttpServletRequest request,
                                                             HttpServletResponse response) {
        return buildResponse(HttpStatus.BAD_REQUEST, ex.getMessage(), request, response);
    }

    @ExceptionHandler(ServiceUnavailableException.class)
    public ResponseEntity<ApiErrorResponse> handleServiceUnavailable(ServiceUnavailableException ex,
                                                                     HttpServletRequest request,
                                                                     HttpServletResponse response) {
        return buildResponse(HttpStatus.SERVICE_UNAVAILABLE, ex.getMessage(), request, response);
    }

    @ExceptionHandler(RateLimitExceededException.class)
    public ResponseEntity<ApiErrorResponse> handleRateLimitExceeded(RateLimitExceededException ex,
                                                                    HttpServletRequest request,
                                                                    HttpServletResponse response) {
        ApiErrorResponse body = ApiErrorResponse.of(
                HttpStatus.TOO_MANY_REQUESTS.value(),
                HttpStatus.TOO_MANY_REQUESTS.getReasonPhrase(),
                ex.getMessage(),
                request.getRequestURI());
        HttpHeaders headers = new HttpHeaders();
        headers.set("Retry-After", String.valueOf(ex.getRetryAfterSeconds()));
        return writeErrorResponse(HttpStatus.TOO_MANY_REQUESTS, body, headers, request, response);
    }

    @ExceptionHandler(com.coderithm.app.embedding.service.EmbeddingException.class)
    public ResponseEntity<ApiErrorResponse> handleEmbeddingFailure(
            com.coderithm.app.embedding.service.EmbeddingException ex,
            HttpServletRequest request,
            HttpServletResponse response) {
        String safeMsg = sanitizer.sanitizeErrorMessage(ex.getMessage());
        log.warn("Embedding error for request {}: {}", request.getRequestURI(), safeMsg);
        return buildResponse(HttpStatus.BAD_GATEWAY, safeMsg, request, response);
    }

    @ExceptionHandler(com.coderithm.app.rag.service.ChatProviderException.class)
    public ResponseEntity<ApiErrorResponse> handleChatProviderFailure(
            com.coderithm.app.rag.service.ChatProviderException ex,
            HttpServletRequest request,
            HttpServletResponse response) {
        String safeMsg = sanitizer.sanitizeErrorMessage(ex.getMessage());
        log.warn("Chat provider error for request {}: {}", request.getRequestURI(), safeMsg);
        return buildResponse(HttpStatus.BAD_GATEWAY, safeMsg, request, response);
    }

    @ExceptionHandler(com.coderithm.app.agent.service.McpIntegrationException.class)
    public ResponseEntity<ApiErrorResponse> handleMcpIntegrationFailure(
            com.coderithm.app.agent.service.McpIntegrationException ex,
            HttpServletRequest request,
            HttpServletResponse response) {
        String safeMsg = sanitizer.sanitizeErrorMessage(ex.getMessage());
        log.warn("MCP integration error for request {}: {}", request.getRequestURI(), safeMsg);
        return buildResponse(HttpStatus.BAD_GATEWAY, safeMsg, request, response);
    }

    @ExceptionHandler(AuthenticationException.class)
    public ResponseEntity<ApiErrorResponse> handleSpringAuth(AuthenticationException ex,
                                                             HttpServletRequest request,
                                                             HttpServletResponse response) {
        return buildResponse(HttpStatus.UNAUTHORIZED, "Authentication failed", request, response);
    }

    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<ApiErrorResponse> handleAccessDenied(AccessDeniedException ex,
                                                               HttpServletRequest request,
                                                               HttpServletResponse response) {
        return buildResponse(HttpStatus.FORBIDDEN, "Access denied", request, response);
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiErrorResponse> handleValidation(MethodArgumentNotValidException ex,
                                                             HttpServletRequest request,
                                                             HttpServletResponse response) {
        List<ApiErrorResponse.FieldValidationError> fieldErrors = ex.getBindingResult()
                .getFieldErrors()
                .stream()
                .map(err -> new ApiErrorResponse.FieldValidationError(
                        err.getField(),
                        err.getDefaultMessage() != null ? err.getDefaultMessage() : "Invalid value"))
                .toList();

        ApiErrorResponse body = ApiErrorResponse.validation(
                HttpStatus.BAD_REQUEST.value(),
                HttpStatus.BAD_REQUEST.getReasonPhrase(),
                "Validation failed",
                request.getRequestURI(),
                fieldErrors
        );
        return writeErrorResponse(HttpStatus.BAD_REQUEST, body, null, request, response);
    }

    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<ApiErrorResponse> handleConstraintViolation(ConstraintViolationException ex,
                                                                      HttpServletRequest request,
                                                                      HttpServletResponse response) {
        List<ApiErrorResponse.FieldValidationError> fieldErrors = ex.getConstraintViolations()
                .stream()
                .map(v -> new ApiErrorResponse.FieldValidationError(
                        v.getPropertyPath().toString(),
                        v.getMessage()))
                .toList();

        ApiErrorResponse body = ApiErrorResponse.validation(
                HttpStatus.BAD_REQUEST.value(),
                HttpStatus.BAD_REQUEST.getReasonPhrase(),
                "Validation failed",
                request.getRequestURI(),
                fieldErrors
        );
        return writeErrorResponse(HttpStatus.BAD_REQUEST, body, null, request, response);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiErrorResponse> handleUnreadableBody(HttpMessageNotReadableException ex,
                                                                 HttpServletRequest request,
                                                                 HttpServletResponse response) {
        return buildResponse(HttpStatus.BAD_REQUEST, "Malformed JSON request body", request, response);
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ApiErrorResponse> handleTypeMismatch(MethodArgumentTypeMismatchException ex,
                                                               HttpServletRequest request,
                                                               HttpServletResponse response) {
        String message = "Invalid value for parameter '" + ex.getName() + "'";
        return buildResponse(HttpStatus.BAD_REQUEST, message, request, response);
    }

    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<ApiErrorResponse> handleMissingParam(MissingServletRequestParameterException ex,
                                                               HttpServletRequest request,
                                                               HttpServletResponse response) {
        return buildResponse(HttpStatus.BAD_REQUEST, "Missing required parameter '" + ex.getParameterName() + "'", request, response);
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ApiErrorResponse> handleMethodNotAllowed(HttpRequestMethodNotSupportedException ex,
                                                                   HttpServletRequest request,
                                                                   HttpServletResponse response) {
        return buildResponse(HttpStatus.METHOD_NOT_ALLOWED, "HTTP method not allowed for this endpoint", request, response);
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<ApiErrorResponse> handleUnsupportedMedia(HttpMediaTypeNotSupportedException ex,
                                                                   HttpServletRequest request,
                                                                   HttpServletResponse response) {
        return buildResponse(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "Unsupported content type", request, response);
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<ApiErrorResponse> handleMaxUploadSize(MaxUploadSizeExceededException ex,
                                                                HttpServletRequest request,
                                                                HttpServletResponse response) {
        return buildResponse(HttpStatus.PAYLOAD_TOO_LARGE, "Request payload exceeds maximum allowed size", request, response);
    }

    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ApiErrorResponse> handleNoResource(NoResourceFoundException ex,
                                                             HttpServletRequest request,
                                                             HttpServletResponse response) {
        return buildResponse(HttpStatus.NOT_FOUND, "Resource not found", request, response);
    }

    @ExceptionHandler(AsyncRequestTimeoutException.class)
    public ResponseEntity<ApiErrorResponse> handleAsyncTimeout(AsyncRequestTimeoutException ex,
                                                               HttpServletRequest request,
                                                               HttpServletResponse response) {
        return buildResponse(HttpStatus.GATEWAY_TIMEOUT, "Request processing timed out", request, response);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiErrorResponse> handleUnexpected(Exception ex,
                                                             HttpServletRequest request,
                                                             HttpServletResponse response) {
        log.error("Unhandled {} for request {} {}",
                ex.getClass().getSimpleName(), request.getMethod(), request.getRequestURI());
        return buildResponse(HttpStatus.INTERNAL_SERVER_ERROR, "An unexpected internal error occurred", request, response);
    }

    private ResponseEntity<ApiErrorResponse> buildResponse(HttpStatus status,
                                                           String message,
                                                           HttpServletRequest request,
                                                           HttpServletResponse response) {
        ApiErrorResponse body = ApiErrorResponse.of(
                status.value(),
                status.getReasonPhrase(),
                sanitizer.sanitizeErrorMessage(message),
                request.getRequestURI()
        );
        return writeErrorResponse(status, body, null, request, response);
    }

    private ResponseEntity<ApiErrorResponse> writeErrorResponse(HttpStatus status,
                                                                ApiErrorResponse body,
                                                                HttpHeaders extraHeaders,
                                                                HttpServletRequest request,
                                                                HttpServletResponse response) {
        request.removeAttribute(HandlerMapping.PRODUCIBLE_MEDIA_TYPES_ATTRIBUTE);
        if (acceptsJson(request)) {
            ResponseEntity.BodyBuilder builder = ResponseEntity.status(status)
                    .contentType(MediaType.APPLICATION_JSON);
            if (extraHeaders != null) {
                builder.headers(extraHeaders);
            }
            return builder.body(body);
        }

        // Write JSON directly when the client requested only text/event-stream (e.g. SSE POST /api/chat)
        // so content negotiation does not downgrade 4xx/429 errors into HttpMediaTypeNotAcceptableException.
        try {
            response.setStatus(status.value());
            if (extraHeaders != null) {
                extraHeaders.forEach((name, values) -> values.forEach(value -> response.addHeader(name, value)));
            }
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            objectMapper.writeValue(response.getOutputStream(), body);
            response.flushBuffer();
            return null;
        } catch (IOException ex) {
            log.warn("Failed writing direct error response for {}: {}", request.getRequestURI(), ex.getMessage());
            return ResponseEntity.status(status).body(body);
        }
    }

    private boolean acceptsJson(HttpServletRequest request) {
        String accept = request.getHeader(HttpHeaders.ACCEPT);
        if (accept == null || accept.isBlank()) {
            return true;
        }
        String lower = accept.toLowerCase(Locale.ROOT);
        return lower.contains("application/json") || lower.contains("application/*") || lower.contains("*/*");
    }
}
