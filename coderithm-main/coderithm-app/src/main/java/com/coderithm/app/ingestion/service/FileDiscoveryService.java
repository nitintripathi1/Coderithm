package com.coderithm.app.ingestion.service;

import com.coderithm.app.common.util.Sha256Util;
import com.coderithm.app.ingestion.config.IngestionProperties;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

@Service
public class FileDiscoveryService {

    private static final Map<String, String> EXTENSION_TO_LANGUAGE = Map.ofEntries(
            Map.entry("java", "java"),
            Map.entry("cpp", "cpp"),
            Map.entry("cc", "cpp"),
            Map.entry("cxx", "cpp"),
            Map.entry("hpp", "cpp"),
            Map.entry("hh", "cpp"),
            Map.entry("hxx", "cpp"),
            Map.entry("c", "c"),
            Map.entry("h", "c"),
            Map.entry("py", "python"),
            Map.entry("js", "javascript"),
            Map.entry("jsx", "javascript"),
            Map.entry("mjs", "javascript"),
            Map.entry("cjs", "javascript"),
            Map.entry("ts", "typescript"),
            Map.entry("tsx", "typescript"),
            Map.entry("go", "go"),
            Map.entry("rs", "rust"),
            Map.entry("sql", "sql"),
            Map.entry("html", "html"),
            Map.entry("htm", "html"),
            Map.entry("css", "css"),
            Map.entry("scss", "css"),
            Map.entry("json", "json"),
            Map.entry("yml", "yaml"),
            Map.entry("yaml", "yaml"),
            Map.entry("xml", "xml"),
            Map.entry("md", "markdown"),
            Map.entry("markdown", "markdown"),
            Map.entry("txt", "text")
    );

    private static final Set<String> BINARY_AND_GENERATED_EXTENSIONS = Set.of(
            "png", "jpg", "jpeg", "gif", "bmp", "ico", "webp", "svg", "tiff",
            "mp4", "mov", "avi", "mkv", "webm", "mp3", "wav", "ogg", "flac",
            "zip", "tar", "gz", "tgz", "bz2", "xz", "7z", "rar", "jar", "war", "ear",
            "exe", "dll", "so", "dylib", "bin", "class", "o", "a", "pyc", "pyo",
            "pdf", "woff", "woff2", "ttf", "otf", "eot", "map", "lock"
    );

    private static final Set<String> GENERATED_FILENAMES = Set.of(
            "package-lock.json",
            "yarn.lock",
            "pnpm-lock.yaml",
            "cargo.lock",
            "poetry.lock",
            "composer.lock"
    );

    private final IngestionProperties properties;

    public FileDiscoveryService(IngestionProperties properties) {
        this.properties = properties;
    }

    public DiscoveryResult discover(Path workspaceDir) {
        Path canonicalRoot;
        try {
            canonicalRoot = workspaceDir.toRealPath(LinkOption.NOFOLLOW_LINKS);
        } catch (IOException ex) {
            throw new IngestionException("Unable to access cloned repository directory", ex);
        }

        Set<String> excludedDirs = new HashSet<>();
        for (String dir : properties.excludedDirectories()) {
            excludedDirs.add(dir.toLowerCase(Locale.ROOT));
        }

        List<DiscoveredFile> accepted = new ArrayList<>();
        List<SkippedFile> skipped = new ArrayList<>();
        AtomicInteger totalDiscovered = new AtomicInteger(0);

        try {
            Files.walkFileTree(canonicalRoot, EnumSet.noneOf(FileVisitOption.class), Integer.MAX_VALUE,
                    new SimpleFileVisitor<>() {
                        @Override
                        public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                            if (Files.isSymbolicLink(dir)) {
                                return FileVisitResult.SKIP_SUBTREE;
                            }
                            if (!dir.equals(canonicalRoot)) {
                                String dirName = dir.getFileName().toString().toLowerCase(Locale.ROOT);
                                if (excludedDirs.contains(dirName)) {
                                    return FileVisitResult.SKIP_SUBTREE;
                                }
                            }
                            return FileVisitResult.CONTINUE;
                        }

                        @Override
                        public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                            if (Files.isSymbolicLink(file) || !attrs.isRegularFile()) {
                                return FileVisitResult.CONTINUE;
                            }

                            Path realFile;
                            try {
                                realFile = file.toRealPath(LinkOption.NOFOLLOW_LINKS);
                            } catch (IOException ex) {
                                return FileVisitResult.CONTINUE;
                            }

                            if (!realFile.startsWith(canonicalRoot)) {
                                return FileVisitResult.CONTINUE;
                            }

                            int seen = totalDiscovered.incrementAndGet();
                            if (seen > properties.maxFileCount()) {
                                throw new IngestionException(
                                        "Repository exceeds maximum allowed file count of " + properties.maxFileCount());
                            }

                            String relativePath = canonicalRoot.relativize(realFile).toString().replace('\\', '/');
                            processCandidate(realFile, relativePath, attrs.size(), accepted, skipped);
                            return FileVisitResult.CONTINUE;
                        }
                    });
        } catch (IOException ex) {
            throw new IngestionException("Failed while scanning repository files", ex);
        }

        return new DiscoveryResult(totalDiscovered.get(), accepted, skipped);
    }

    private void processCandidate(Path file,
                                  String relativePath,
                                  long sizeBytes,
                                  List<DiscoveredFile> accepted,
                                  List<SkippedFile> skipped) {
        if (sizeBytes > properties.maxFileSizeBytes()) {
            skipped.add(new SkippedFile(relativePath, "FILE_TOO_LARGE", "SIZE_LIMIT"));
            return;
        }

        String fileName = file.getFileName().toString();
        String lowerName = fileName.toLowerCase(Locale.ROOT);
        if (isGeneratedFile(lowerName)) {
            skipped.add(new SkippedFile(relativePath, "GENERATED_FILE", "FILTERED"));
            return;
        }

        String ext = extractExtension(lowerName);
        if (BINARY_AND_GENERATED_EXTENSIONS.contains(ext)) {
            skipped.add(new SkippedFile(relativePath, "BINARY_OR_ASSET_FILE", ext));
            return;
        }

        String language = EXTENSION_TO_LANGUAGE.get(ext);
        if (language == null) {
            skipped.add(new SkippedFile(relativePath, "UNSUPPORTED_FORMAT", ext.isEmpty() ? "no_extension" : ext));
            return;
        }

        byte[] bytes;
        try {
            bytes = Files.readAllBytes(file);
        } catch (IOException ex) {
            skipped.add(new SkippedFile(relativePath, "UNREADABLE_FILE", "IO_ERROR"));
            return;
        }

        if (isBinaryContent(bytes)) {
            skipped.add(new SkippedFile(relativePath, "BINARY_FILE", "BINARY_CONTENT"));
            return;
        }

        String content;
        try {
            content = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
        } catch (CharacterCodingException ex) {
            skipped.add(new SkippedFile(relativePath, "BINARY_FILE", "NON_UTF8"));
            return;
        }

        String contentHash = Sha256Util.sha256Hex(bytes);
        accepted.add(new DiscoveredFile(relativePath, language, contentHash, content));
    }

    private boolean isGeneratedFile(String lowerName) {
        return GENERATED_FILENAMES.contains(lowerName)
                || lowerName.endsWith(".min.js")
                || lowerName.endsWith(".min.css")
                || lowerName.endsWith(".bundle.js")
                || lowerName.endsWith(".pb.go")
                || lowerName.contains(".generated.");
    }

    private String extractExtension(String lowerName) {
        int idx = lowerName.lastIndexOf('.');
        if (idx < 0 || idx == lowerName.length() - 1) {
            return "";
        }
        return lowerName.substring(idx + 1);
    }

    static boolean isBinaryContent(byte[] bytes) {
        int sampleSize = Math.min(bytes.length, 8192);
        for (int i = 0; i < sampleSize; i++) {
            if (bytes[i] == 0) {
                return true;
            }
        }
        return false;
    }

    public record DiscoveredFile(String relativePath, String language, String contentHash, String content) {
    }

    public record SkippedFile(String relativePath, String reason, String category) {
    }

    public record DiscoveryResult(int totalFilesDiscovered,
                                  List<DiscoveredFile> acceptedFiles,
                                  List<SkippedFile> skippedFiles) {
    }
}
