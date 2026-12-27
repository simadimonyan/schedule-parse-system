package app.configuration;

import app.repository.models.dto.api.teacher.TeacherPortfolio;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Map;

/** Read one immutable snapshot at boot. No requests to IMSIT on schedule reads. */
@Slf4j
final class ImportedTeacherPortfolios {
    static final int MAX_PHOTO = 512 * 1024;
    static final int MAX_TOTAL = 32 * 1024 * 1024;
    private record Row(long id, String label, boolean published, TeacherPortfolio portfolio, String photo) {}
    record Profile(String label, TeacherPortfolio portfolio, String key, byte[] bytes) {}

    static Map<Long, Profile> load(ObjectMapper json, String path, String publicBase) {
        if (path.isBlank()) return Map.of();
        try {
            Path folder = Path.of(path);
            var snapshot = read(json, readFile(folder.resolve("directory.json"), 2 * 1024 * 1024),
                    publicBase, key -> readPhoto(folder, key));
            log.info("Loaded {} public teacher portfolios", snapshot.size());
            return snapshot;
        } catch (IOException | IllegalArgumentException e) {
            log.error("Teacher import unavailable ({}), using manual entries only", e.getClass().getSimpleName());
            return Map.of();
        }
    }

    interface PhotoReader {
        byte[] read(String key) throws IOException;
    }

    static Map<Long, Profile> read(ObjectMapper json, byte[] manifest, String publicBase, PhotoReader reader)
            throws IOException {
        String base = publicBase.replaceFirst("/+$", "");
        URI uri = URI.create(base);
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null
                || uri.getQuery() != null || uri.getFragment() != null) {
            throw new IllegalArgumentException("Expected a public HTTPS API base");
        }
        Row[] rows = json.readValue(manifest, Row[].class);
        if (rows == null) throw new IOException("Missing teacher directory");
        var result = new HashMap<Long, Profile>();
        var ids = new HashSet<Long>();
        int total = 0;
        for (Row row : rows) {
            if (row == null || row.id() <= 0 || !ids.add(row.id())) throw new IOException("Invalid teacher id");
            var p = row.portfolio();
            if (!row.published() || row.label() == null || row.label().isBlank() || p == null) continue;
            byte[] photo = row.photo() != null && row.photo().matches("[a-f0-9]{64}")
                    ? reader.read(row.photo()) : null;
            if (photo != null) total += photo.length;
            if (total > MAX_TOTAL) throw new IOException("Photo budget exceeded");
            String url = photo == null ? null : base + PublicTeacherDirectory.PHOTO_PATH + row.id() + "/" + row.photo() + ".jpg";
            var portfolio = new TeacherPortfolio(p.fullName(), url, p.position(), p.department(), p.degree(), p.description());
            result.put(row.id(), new Profile(row.label(), portfolio, row.photo(), photo));
        }
        return Map.copyOf(result);
    }

    private static byte[] readFile(Path file, int limit) throws IOException {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Missing file");
        try (var stream = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            var data = stream.readNBytes(limit + 1);
            if (data.length > limit) throw new IOException("Oversized file");
            return data;
        }
    }

    private static byte[] readPhoto(Path folder, String key) {
        try {
            return verifyPhoto(key, readFile(folder.resolve(key + ".jpg"), MAX_PHOTO));
        } catch (IOException ignored) {
            return null;
        }
    }

    static byte[] verifyPhoto(String key, byte[] data) {
        try {
            if (data.length < 4 || data[0] != (byte) 0xff || data[1] != (byte) 0xd8
                    || data[data.length - 2] != (byte) 0xff || data[data.length - 1] != (byte) 0xd9) return null;
            var digest = MessageDigest.getInstance("SHA-256").digest(data);
            return key.equals(HexFormat.of().formatHex(digest)) ? data : null;
        } catch (NoSuchAlgorithmException ignored) {
            return null;
        }
    }
}
