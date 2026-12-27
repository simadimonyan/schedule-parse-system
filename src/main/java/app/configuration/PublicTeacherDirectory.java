package app.configuration;

import app.repository.models.dto.api.teacher.TeacherPortfolio;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.util.Map;

@Component
@ConfigurationProperties(prefix = "schedule.public-directory")
public class PublicTeacherDirectory {
    public static final String PHOTO_PATH = "/api/v1/teacher-photos/";
    public record Portrait(String label, byte[] bytes) {}
    public record Entry(boolean published, String label, TeacherPortfolio portfolio) {}

    private Map<Long, Entry> teachers = Map.of();

    private volatile Map<Long, ImportedTeacherPortfolios.Profile> imported = Map.of();

    void replaceImport(Map<Long, ImportedTeacherPortfolios.Profile> snapshot) {
        imported = Map.copyOf(snapshot);
    }

    @Autowired
    void loadImport(ObjectMapper json, @Value("${schedule.portfolio.path:}") String path,
                    @Value("${schedule.portfolio.public-base:https://api.myimsit.ru/schedule}") String base,
                    @Value("${schedule.s3.enabled:false}") boolean s3Enabled) {
        if (!s3Enabled) imported = ImportedTeacherPortfolios.load(json, path, base);
    }

    public Portrait photo(long id, String key) {
        var profile = imported.get(id);
        if (teachers.containsKey(id) || profile == null || profile.bytes() == null
                || !profile.key().equals(key)) return null;
        return new Portrait(profile.label(), profile.bytes().clone());
    }

    public void setTeachers(Map<Long, Entry> teachers) {
        this.teachers = Map.copyOf(teachers);
    }

    public TeacherPortfolio lookup(Long id, String label) {
        if (id == null || label == null) return null;
        Entry entry = teachers.get(id);
        // A manual entry (even a hidden one or a stale label) always overrides the import.
        if (entry == null) {
            var profile = imported.get(id);
            return profile != null && profile.label().equals(label) ? profile.portfolio() : null;
        }
        if (!entry.published() || !label.equals(entry.label())) return null;
        var profile = entry.portfolio();
        if (profile == null || profile.photoUrl() == null) return profile;
        try {
            URI photo = URI.create(profile.photoUrl());
            if ("https".equalsIgnoreCase(photo.getScheme()) && photo.getHost() != null
                    && photo.getUserInfo() == null) return profile;
        } catch (IllegalArgumentException ignored) {
            // An invalid image never prevents the schedule from loading.
        }
        return new TeacherPortfolio(profile.fullName(), null, profile.position(),
                profile.department(), profile.degree(), profile.description());
    }
}
