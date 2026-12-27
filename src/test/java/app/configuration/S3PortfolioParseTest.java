package app.configuration;

import app.controller.api.TeacherController;
import app.controller.api.TeacherPhotoController;
import app.controller.api.TeacherPortfolioController;
import app.repository.dao.TeacherRepository;
import app.repository.models.dto.mappers.GroupMapper;
import app.repository.models.dto.mappers.ScheduleMapper;
import app.repository.models.dto.mappers.TeacherMapper;
import app.repository.models.entity.Teacher;
import app.security.AdminAccess;
import app.security.TokenAuthenticationProvider;
import app.security.UserTokenVerifier;
import app.service.persistence.SchedulePersistenceService;
import app.service.portfolio.TeacherPortfolioService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Optional;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

// Explicit opt-in. Reads three public IMSIT portfolios and writes to the disposable loopback bucket only.
@EnabledIfEnvironmentVariable(named = "ACADEMY_TEST_PARSE", matches = "loopback")
@WebMvcTest(controllers = {TeacherPortfolioController.class, TeacherController.class, TeacherPhotoController.class},
        properties = {"spring.config.name=teacher-tests", "schedule.access.token=fixture",
                "schedule.admin.token=operator", "schedule.s3.enabled=true", "schedule.s3.local=true",
                "schedule.portfolio.public-base=https://example.org"})
@Import({S3Storage.class, S3PortfolioSync.class, TeacherPortfolioService.class, AsyncConfiguration.class,
        PublicTeacherDirectory.class, TeacherMapper.class, ScheduleMapper.class, GroupMapper.class,
        SecurityConfiguration.class, TokenAuthenticationProvider.class, AdminAccess.class})
class S3PortfolioParseTest {
    @Autowired MockMvc mvc;
    @Autowired TeacherPortfolioService jobs;
    @Autowired ObjectMapper json;
    @MockitoBean TeacherRepository teachers;
    @MockitoBean SchedulePersistenceService service;
    @MockitoBean UserTokenVerifier users;

    @DynamicPropertySource
    static void loopbackOnly(DynamicPropertyRegistry registry) {
        String endpoint = System.getenv("S3_ENDPOINT");
        assertTrue(endpoint.matches("http://127[.]0[.]0[.]1:[0-9]+"));
        assertEquals("schedule-test", System.getenv("S3_BUCKET"));
        registry.add("S3_ENDPOINT", () -> endpoint);
        registry.add("S3_BUCKET", () -> "schedule-test");
        registry.add("S3_REGION", () -> "us-east-1");
        registry.add("S3_ACCESS_KEY", () -> System.getenv("S3_ACCESS_KEY"));
        registry.add("S3_SECRET_KEY", () -> System.getenv("S3_SECRET_KEY"));
    }

    @Test void parseFromSiteThenImmediatelyReadThroughTeacherApi() throws Exception {
        var rows = json.readTree(Path.of(System.getenv("ACADEMY_TEST_PORTFOLIOS"), "directory.json").toFile());
        var roster = new ArrayList<Teacher>();
        for (var row : rows) {
            if (!row.hasNonNull("photo")) continue;
            var t = new Teacher();
            t.setId(row.get("id").asLong());
            t.setLabel(row.get("label").asText());
            roster.add(t);
            when(teachers.findById(t.getId())).thenReturn(Optional.of(t));
            if (roster.size() == 3) break;
        }
        assertEquals(3, roster.size());
        when(teachers.findAll()).thenReturn(roster);
        when(service.getTeachers(null)).thenReturn(roster);
        mvc.perform(post("/api/v1/teachers/portfolio/parse").header("Authorization", "Bearer fixture")
                        .header("X-Admin-Token", "Bearer operator"))
                .andExpect(status().isAccepted());
        await().atMost(Duration.ofMinutes(3)).until(() -> jobs.status().state() != TeacherPortfolioService.State.RUNNING);
        assertEquals(TeacherPortfolioService.State.SUCCEEDED, jobs.status().state());
        var result = jobs.status().result();
        assertEquals(3, result.teachers());
        var body = mvc.perform(get("/api/v1/teachers/search").header("Authorization", "Bearer fixture"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        int photos = 0;
        for (var row : json.readTree(body).get("teachers")) {
            var profile = row.path("portfolio");
            if (!profile.hasNonNull("photoUrl")) continue;
            assertFalse(profile.path("fullName").asText().isBlank());
            String photo = profile.get("photoUrl").asText();
            assertTrue(photo.startsWith("https://example.org/api/v1/teacher-photos/" + row.get("id") + "/"));
            mvc.perform(get(photo.substring("https://example.org".length()))).andExpect(status().isOk())
                    .andExpect(content().contentType("image/jpeg"));
            photos++;
        }
        assertTrue(photos > 0);
        assertEquals(result.photos(), photos);
        System.out.println("Verified live IMSIT to local S3 to teacher API: " + result);
    }
}
