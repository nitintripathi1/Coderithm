package com.coderithm.app.common.security;

import com.coderithm.app.common.exception.ApiErrorResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

/**
 * Enforces an explicit HTTP request body size cap across JSON and form requests,
 * protecting against oversized or chunked payload DoS attacks.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class RequestSizeLimitFilter extends OncePerRequestFilter {

    private final long maxBodyBytes;
    private final ObjectMapper objectMapper;

    public RequestSizeLimitFilter(@Value("${coderithm.security.request.max-body-bytes:262144}") long maxBodyBytes,
                                  ObjectMapper objectMapper) {
        if (maxBodyBytes <= 0) {
            throw new IllegalArgumentException("coderithm.security.request.max-body-bytes must be positive");
        }
        this.maxBodyBytes = maxBodyBytes;
        this.objectMapper = objectMapper;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        long contentLength = request.getContentLengthLong();
        if (contentLength > maxBodyBytes) {
            writePayloadTooLarge(request, response);
            return;
        }

        BoundedBodyRequestWrapper wrappedRequest = new BoundedBodyRequestWrapper(request, maxBodyBytes);
        try {
            filterChain.doFilter(wrappedRequest, response);
        } catch (PayloadTooLargeException ex) {
            if (!response.isCommitted()) {
                writePayloadTooLarge(request, response);
            }
        } catch (ServletException ex) {
            if (containsPayloadTooLarge(ex) && !response.isCommitted()) {
                writePayloadTooLarge(request, response);
                return;
            }
            throw ex;
        }
    }

    private boolean containsPayloadTooLarge(Throwable throwable) {
        Throwable cursor = throwable;
        while (cursor != null) {
            if (cursor instanceof PayloadTooLargeException) {
                return true;
            }
            cursor = cursor.getCause();
        }
        return false;
    }

    private void writePayloadTooLarge(HttpServletRequest request, HttpServletResponse response) throws IOException {
        response.setStatus(HttpStatus.PAYLOAD_TOO_LARGE.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        ApiErrorResponse error = ApiErrorResponse.of(
                HttpStatus.PAYLOAD_TOO_LARGE.value(),
                HttpStatus.PAYLOAD_TOO_LARGE.getReasonPhrase(),
                "Request payload exceeds maximum allowed size of " + maxBodyBytes + " bytes",
                request.getRequestURI());
        objectMapper.writeValue(response.getOutputStream(), error);
        response.flushBuffer();
    }

    private static final class BoundedBodyRequestWrapper extends HttpServletRequestWrapper {
        private final long maxBytes;
        private byte[] cachedBody;

        private BoundedBodyRequestWrapper(HttpServletRequest request, long maxBytes) {
            super(request);
            this.maxBytes = maxBytes;
        }

        @Override
        public ServletInputStream getInputStream() throws IOException {
            byte[] body = readBoundedBody();
            return new CachedServletInputStream(body);
        }

        @Override
        public BufferedReader getReader() throws IOException {
            String encoding = getCharacterEncoding();
            Charset charset = (encoding != null && !encoding.isBlank())
                    ? Charset.forName(encoding)
                    : StandardCharsets.UTF_8;
            return new BufferedReader(new InputStreamReader(getInputStream(), charset));
        }

        private byte[] readBoundedBody() throws IOException {
            if (cachedBody != null) {
                return cachedBody;
            }
            try (ServletInputStream raw = super.getInputStream();
                 ByteArrayOutputStream buffer = new ByteArrayOutputStream()) {
                byte[] chunk = new byte[4096];
                long total = 0;
                int read;
                while ((read = raw.read(chunk)) != -1) {
                    total += read;
                    if (total > maxBytes) {
                        throw new PayloadTooLargeException();
                    }
                    buffer.write(chunk, 0, read);
                }
                cachedBody = buffer.toByteArray();
                return cachedBody;
            }
        }
    }

    private static final class CachedServletInputStream extends ServletInputStream {
        private final byte[] body;
        private int index = 0;

        private CachedServletInputStream(byte[] body) {
            this.body = body;
        }

        @Override
        public boolean isFinished() {
            return index >= body.length;
        }

        @Override
        public boolean isReady() {
            return true;
        }

        @Override
        public void setReadListener(ReadListener readListener) {
            // Synchronous cached stream
        }

        @Override
        public int read() {
            if (index >= body.length) {
                return -1;
            }
            return body[index++] & 0xFF;
        }

        @Override
        public int read(byte[] b, int off, int len) {
            if (index >= body.length) {
                return -1;
            }
            int toCopy = Math.min(len, body.length - index);
            System.arraycopy(body, index, b, off, toCopy);
            index += toCopy;
            return toCopy;
        }
    }

    private static final class PayloadTooLargeException extends RuntimeException {
    }
}
