package com.coderithm.app.ingestion.service;

import com.coderithm.app.common.exception.BadRequestException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.util.Locale;
import java.util.regex.Pattern;

@Component
public class GitUrlValidator {

    private static final String ALLOWED_SCHEME = "https";
    private static final String ALLOWED_HOST = "github.com";
    private static final Pattern SAFE_SEGMENT = Pattern.compile("^[A-Za-z0-9_.-]+$");
    private static final Pattern SAFE_BRANCH = Pattern.compile("^[A-Za-z0-9._/-]+$");

    private final HostAddressResolver hostAddressResolver;

    @Autowired
    public GitUrlValidator() {
        this(InetAddress::getAllByName);
    }

    public GitUrlValidator(HostAddressResolver hostAddressResolver) {
        this.hostAddressResolver = hostAddressResolver;
    }

    public String validatePublicGithubUrl(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            throw new BadRequestException("Repository URL must not be blank");
        }

        String trimmed = rawUrl.trim();
        if (trimmed.contains("\\") || trimmed.contains("%") || hasWhitespaceOrControl(trimmed)) {
            throw new BadRequestException("Repository URL contains disallowed encoding or whitespace");
        }

        URI uri;
        try {
            uri = new URI(trimmed);
        } catch (URISyntaxException ex) {
            throw new BadRequestException("Repository URL is malformed");
        }

        if (uri.getScheme() == null || !ALLOWED_SCHEME.equalsIgnoreCase(uri.getScheme())) {
            throw new BadRequestException("Only HTTPS GitHub repository URLs are allowed");
        }

        if (uri.getUserInfo() != null) {
            throw new BadRequestException("Repository URL must not contain credentials");
        }

        if (uri.getHost() == null || !ALLOWED_HOST.equals(uri.getHost().toLowerCase(Locale.ROOT))) {
            throw new BadRequestException("Only public github.com repositories are supported");
        }

        if (uri.getPort() != -1 && uri.getPort() != 443) {
            throw new BadRequestException("Unexpected port in repository URL");
        }

        if (uri.getRawQuery() != null || uri.getRawFragment() != null) {
            throw new BadRequestException("Repository URL must not contain query parameters or fragments");
        }

        assertHostResolvesPublicly(uri.getHost());

        String path = uri.getPath();
        if (path == null || path.isBlank()) {
            throw new BadRequestException("Repository URL must include owner and repository name");
        }

        String normalizedPath = path.startsWith("/") ? path.substring(1) : path;
        while (normalizedPath.endsWith("/")) {
            normalizedPath = normalizedPath.substring(0, normalizedPath.length() - 1);
        }
        if (normalizedPath.endsWith(".git")) {
            normalizedPath = normalizedPath.substring(0, normalizedPath.length() - 4);
        }

        String[] segments = normalizedPath.split("/");
        if (segments.length != 2) {
            throw new BadRequestException("Repository URL must be in the format https://github.com/owner/repo");
        }

        for (String segment : segments) {
            if (segment.isBlank()
                    || ".".equals(segment)
                    || "..".equals(segment)
                    || segment.contains("..")
                    || !SAFE_SEGMENT.matcher(segment).matches()) {
                throw new BadRequestException("Repository URL contains unsafe path characters");
            }
        }

        return "https://github.com/" + segments[0] + "/" + segments[1];
    }

    public String validateBranchName(String branch) {
        if (branch == null || branch.isBlank()) {
            throw new BadRequestException("Branch name must not be blank");
        }
        String trimmed = branch.trim();
        if (trimmed.startsWith("-")
                || trimmed.startsWith("/")
                || trimmed.endsWith("/")
                || trimmed.contains("..")
                || trimmed.contains("//")
                || !SAFE_BRANCH.matcher(trimmed).matches()) {
            throw new BadRequestException("Invalid branch name");
        }
        return trimmed;
    }

    public void assertHostResolvesPublicly(String host) {
        try {
            InetAddress[] addresses = hostAddressResolver.resolve(host);
            if (addresses == null) {
                return;
            }
            for (InetAddress address : addresses) {
                if (isDisallowedAddress(address)) {
                    throw new BadRequestException("Repository host resolves to a restricted or private network address");
                }
            }
        } catch (UnknownHostException ignored) {
            // Offline validation environments still enforce host == github.com above; clone verifies connectivity.
        }
    }

    static boolean isDisallowedAddress(InetAddress address) {
        if (address.isAnyLocalAddress()
                || address.isLoopbackAddress()
                || address.isLinkLocalAddress()
                || address.isSiteLocalAddress()
                || address.isMulticastAddress()) {
            return true;
        }
        byte[] bytes = address.getAddress();
        if (bytes.length == 4) {
            int first = Byte.toUnsignedInt(bytes[0]);
            int second = Byte.toUnsignedInt(bytes[1]);
            // Carrier-grade NAT 100.64.0.0/10 and benchmark 198.18.0.0/15
            if (first == 100 && second >= 64 && second <= 127) {
                return true;
            }
            if (first == 198 && (second == 18 || second == 19)) {
                return true;
            }
            if (first == 0) {
                return true;
            }
        } else if (address instanceof Inet6Address) {
            int first = Byte.toUnsignedInt(bytes[0]);
            // Unique local IPv6 (fc00::/7)
            if ((first & 0xFE) == 0xFC) {
                return true;
            }
        }
        return false;
    }

    private boolean hasWhitespaceOrControl(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isWhitespace(c) || c < 0x20 || c == 0x7F) {
                return true;
            }
        }
        return false;
    }

    @FunctionalInterface
    public interface HostAddressResolver {
        InetAddress[] resolve(String host) throws UnknownHostException;
    }
}
