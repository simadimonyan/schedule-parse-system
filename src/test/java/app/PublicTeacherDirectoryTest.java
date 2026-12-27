package app;

import app.configuration.PublicTeacherDirectory;
import app.configuration.PublicTeacherDirectory.Entry;
import app.repository.models.dto.api.teacher.TeacherPortfolio;
import app.repository.models.dto.mappers.TeacherMapper;
import app.repository.models.entity.Teacher;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import static org.junit.jupiter.api.Assertions.*;

class PublicTeacherDirectoryTest {
    @Test void bindsTheDirectoryAndDiscardsUnsafePhotoLinks() {
        var directory = new PublicTeacherDirectory();
        String key = "schedule.public-directory.teachers[12].";
        var source = new MapConfigurationPropertySource(Map.of(
                key + "published", "true",
                key + "label", "Тест А.",
                key + "portfolio.full-name", "Тест Анна",
                key + "portfolio.photo-url", "http://example.org/test.jpg"));
        new Binder(source).bind("schedule.public-directory", Bindable.ofInstance(directory));
        var profile = directory.lookup(12L, "Тест А.");
        assertNotNull(profile);
        assertEquals("Тест Анна", profile.fullName());
        assertNull(profile.photoUrl());
    }

    @Test void onlyPublishedAndMatchingEntriesReachTheResponse() throws Exception {
        var directory = new PublicTeacherDirectory();
        var mapper = new TeacherMapper(directory);
        var teacher = new Teacher();
        teacher.setId(1L);
        teacher.setLabel("Тест А.");
        var profile = new TeacherPortfolio("Тест Анна", "https://example.org/test.jpg", "Доцент",
                "Математика", null, "Описание");
        var json = new ObjectMapper();
        assertFalse(json.valueToTree(mapper.toTeacherResponse(teacher)).has("portfolio"));
        directory.setTeachers(Map.of(1L, new Entry(false, "Тест А.", profile)));
        assertNull(mapper.toTeacherResponse(teacher).portfolio());
        directory.setTeachers(Map.of(1L, new Entry(true, "Тест А.", profile)));
        assertEquals(profile, mapper.toTeacherResponse(teacher).portfolio());
        teacher.setId(2L);
        assertNull(mapper.toTeacherResponse(teacher).portfolio());
        teacher.setId(1L);
        teacher.setLabel("Другой Б.");
        assertNull(mapper.toTeacherResponse(teacher).portfolio());
    }
}
