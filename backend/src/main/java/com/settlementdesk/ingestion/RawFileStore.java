package com.settlementdesk.ingestion;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.HexFormat;
import java.util.UUID;

@Component
public class RawFileStore {
    private final Path root;
    private final CsvContract contract;

    public RawFileStore(@Value("${app.raw-dir}") Path rawDirectory, CsvContract contract) {
        this.root = rawDirectory.toAbsolutePath().normalize();
        this.contract = contract;
    }

    public Path resolve(UUID id) {
        return root.resolve(id + ".csv");
    }

    public String store(UUID id, String source, MultipartFile file) throws IOException {
        Files.createDirectories(root);
        Path temp = Files.createTempFile(root, "upload-", ".tmp");
        var hash = CsvContract.digest();
        try {
            try (var input = file.getInputStream();
                 var channel = FileChannel.open(temp, StandardOpenOption.WRITE)) {
                byte[] buffer = new byte[16 * 1024];
                int length;
                while ((length = input.read(buffer)) != -1) {
                    hash.update(buffer, 0, length);
                    var bytes = ByteBuffer.wrap(buffer, 0, length);
                    while (bytes.hasRemaining()) {
                        channel.write(bytes);
                    }
                }
                channel.force(true);
            }
            validateHeader(temp, source);
            Files.move(temp, resolve(id), StandardCopyOption.ATOMIC_MOVE);
            return HexFormat.of().formatHex(hash.digest());
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private void validateHeader(Path temp, String source) throws IOException {
        try (var reader = Files.newBufferedReader(temp, StandardCharsets.UTF_8)) {
            char[] head = new char[1024];
            int length = 0;
            int next;
            while ((next = reader.read()) != -1 && next != '\r' && next != '\n') {
                if (length == head.length) {
                    throw new IllegalArgumentException("CSV başlığı geçersiz.");
                }
                head[length++] = (char) next;
            }
            String actual = new String(head, 0, length);
            if (actual.startsWith("\uFEFF")) {
                actual = actual.substring(1);
            }
            if (!contract.header(source).equals(actual)) {
                throw new IllegalArgumentException("CSV başlığı seçilen dosya kaynağıyla uyuşmuyor.");
            }
        }
    }

    public void discard(UUID id) throws IOException {
        Files.deleteIfExists(resolve(id));
    }
}
