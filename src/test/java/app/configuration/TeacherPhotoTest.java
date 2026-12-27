package app.configuration;

import app.controller.api.GroupController;
import app.controller.api.TeacherController;
import app.controller.api.TeacherPhotoController;
import app.repository.dao.TeacherRepository;
import app.repository.models.dto.mappers.GroupMapper;
import app.repository.models.dto.mappers.ScheduleMapper;
import app.repository.models.dto.mappers.TeacherMapper;
import app.repository.models.entity.Group;
import app.repository.models.entity.Schedule;
import app.repository.models.entity.Teacher;
import app.security.TokenAuthenticationProvider;
import app.security.UserTokenVerifier;
import app.service.persistence.SchedulePersistenceService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(controllers = {TeacherPhotoController.class, TeacherController.class, GroupController.class},
        properties = {"spring.config.name=teacher-tests", "schedule.access.token=fixture",
                "schedule.portfolio.public-base=https://example.org/schedule/",
                "schedule.public-directory.teachers[13].published=false"})
@Import({PublicTeacherDirectory.class, TeacherMapper.class, GroupMapper.class, ScheduleMapper.class,
        SecurityConfiguration.class, TokenAuthenticationProvider.class})
class TeacherPhotoTest {
    @Autowired MockMvc mvc;
    @Autowired PublicTeacherDirectory directory;
    @MockitoBean TeacherRepository teachers;
    @MockitoBean SchedulePersistenceService service;
    @MockitoBean UserTokenVerifier users;
    @TempDir static Path folder;
    static byte[] jpeg;
    static String key;
    static final String LABEL = "Тестова А.В.";
    static final String SEARCH = "/api/v1/teachers/search";
    static final String TOKEN = "Bearer fixture";
    static final String ROW = """
            {"id":%d,"label":"Тестова А.В.","published":%s,"photo":"%s",
             "portfolio":{"fullName":"Тестова Анна Викторовна","department":"Кафедра",
             "position":"Доцент","degree":"к.т.н.","description":"Описание",
             "photoUrl":"https://external.invalid/ignored.jpg"}}
            """;

    @DynamicPropertySource
    static void prepare(DynamicPropertyRegistry registry) throws Exception {
        var output = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(10, 12, BufferedImage.TYPE_INT_RGB), "jpg", output);
        jpeg = output.toByteArray();
        key = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(jpeg));
        Files.write(folder.resolve(key + ".jpg"), jpeg);
        String bad = "b".repeat(64);
        Files.write(folder.resolve(bad + ".jpg"), jpeg);
        Files.writeString(folder.resolve("directory.json"), "[" + String.join(",",
                ROW.formatted(12, true, key), ROW.formatted(13, true, key),
                ROW.formatted(14, false, key), ROW.formatted(15, true, bad),
                ROW.formatted(16, true, "../file"), ROW.formatted(17, true, "a".repeat(64))) + "]");
        registry.add("schedule.portfolio.path", folder::toString);
    }

    @BeforeEach void setup() {
        var teacher = new Teacher();
        teacher.setId(12L);
        teacher.setLabel(LABEL);
        when(teachers.findById(12L)).thenReturn(Optional.of(teacher));
        when(service.getTeachers(null)).thenReturn(List.of(teacher));
        when(service.getTeacher(LABEL)).thenReturn(teacher);
        var schedule = new Schedule();
        schedule.setGroup(new Group());
        schedule.setTeacher(teacher);
        when(service.getTeacherSchedule(LABEL, null, null, 1)).thenReturn(List.of(schedule));
        when(service.getGroupSchedule("T", null, null, 1)).thenReturn(List.of(schedule));
    }

    @Test void scheduleAndSearchExposeSamePhotoWithoutOpeningProtectedRoutes() throws Exception {
        String path = "/api/v1/teacher-photos/12/" + key + ".jpg";
        String url = "https://example.org/schedule" + path;
        mvc.perform(get(SEARCH)).andExpect(status().isForbidden());
        mvc.perform(get(SEARCH).header("Authorization", TOKEN)).andExpect(status().isOk())
                .andExpect(jsonPath("$.teachers[0].portfolio.photoUrl").value(url));
        mvc.perform(get("/api/v1/teachers/{teacher}", LABEL).header("Authorization", TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.label").value(LABEL))
                .andExpect(jsonPath("$.portfolio.fullName").value("Тестова Анна Викторовна"))
                .andExpect(jsonPath("$.portfolio.photoUrl").value(url))
                .andExpect(jsonPath("$.portfolio.position").value("Доцент"))
                .andExpect(jsonPath("$.portfolio.degree").value("к.т.н."))
                .andExpect(jsonPath("$.portfolio.department").value("Кафедра"))
                .andExpect(jsonPath("$.portfolio.description").value("Описание"))
                .andExpect(jsonPath("$.portfolio.source").doesNotExist());
        mvc.perform(get("/api/v1/teachers/schedule").param("teacher", LABEL).param("weekCount", "1")
                        .header("Authorization", TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.schedule[0].teacher.portfolio.photoUrl").value(url))
                .andExpect(jsonPath("$.schedule[0].teacher.portfolio.fullName").value("Тестова Анна Викторовна"));
        mvc.perform(get("/api/v1/groups/schedule").param("group", "T").param("weekCount", "1")
                        .header("Authorization", TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.schedule[0].teacher.portfolio.photoUrl").value(url))
                .andExpect(jsonPath("$.schedule[0].teacher.portfolio.department").value("Кафедра"));
        mvc.perform(get(path)).andExpect(status().isOk()).andExpect(content().contentType("image/jpeg"))
                .andExpect(content().bytes(jpeg)).andExpect(header().string("ETag", "\"" + key + "\""));
        mvc.perform(get(path).header("If-None-Match", "\"" + key + "\"")).andExpect(status().isNotModified());
    }

    @Test void idLabelVersionAndPublicationMustStillMatch() throws Exception {
        assertNull(directory.lookup(12L, "Другая А.В."));
        assertNull(directory.lookup(13L, LABEL)); // local opt-out
        assertNull(directory.lookup(14L, LABEL)); // unpublished in file
        for (long id : List.of(13L, 14L, 88L)) {
            mvc.perform(get("/api/v1/teacher-photos/" + id + "/" + key + ".jpg")).andExpect(status().isNotFound());
        }
        mvc.perform(get("/api/v1/teacher-photos/12/wrong.jpg")).andExpect(status().isNotFound());
        verifyNoInteractions(teachers);
        var other = new Teacher();
        other.setLabel("Другая А.В.");
        when(teachers.findById(12L)).thenReturn(Optional.of(other));
        mvc.perform(get("/api/v1/teacher-photos/12/" + key + ".jpg")).andExpect(status().isNotFound());
    }

    @Test void missingTamperedAndUnsafeImagesKeepText() {
        for (long id : List.of(15L, 16L, 17L)) {
            var portfolio = directory.lookup(id, LABEL);
            assertEquals("Тестова Анна Викторовна", portfolio.fullName());
            assertNull(portfolio.photoUrl());
        }
    }

    @Test void invalidSnapshotAndBaseFailClosed(@TempDir Path bad) throws Exception {
        var json = new ObjectMapper();
        String row = ROW.formatted(1, true, key);
        Files.writeString(bad.resolve("directory.json"), "[" + row + "," + row + "]");
        assertTrue(ImportedTeacherPortfolios.load(json, bad.toString(), "https://api.example.org").isEmpty());
        assertTrue(ImportedTeacherPortfolios.load(json, folder.toString(), "http://api.example.org").isEmpty());
        assertTrue(ImportedTeacherPortfolios.load(json, "", "https://api.example.org").isEmpty());
    }
}
