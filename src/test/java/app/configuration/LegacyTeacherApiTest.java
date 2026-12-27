package app.configuration;

import app.controller.api.GroupController;
import app.controller.api.TeacherController;
import app.repository.models.dto.api.teacher.TeacherPortfolio;
import app.repository.models.dto.mappers.GroupMapper;
import app.repository.models.dto.mappers.ScheduleMapper;
import app.repository.models.dto.mappers.TeacherMapper;
import app.repository.models.entity.Group;
import app.repository.models.entity.Schedule;
import app.repository.models.entity.Teacher;
import app.security.TokenAuthenticationProvider;
import app.security.UserTokenVerifier;
import app.service.persistence.SchedulePersistenceService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = {TeacherController.class, GroupController.class},
        properties = {"spring.config.name=teacher-tests", "schedule.access.token=fixture"})
@Import({TeacherMapper.class, GroupMapper.class, ScheduleMapper.class,
        SecurityConfiguration.class, TokenAuthenticationProvider.class})
class LegacyTeacherApiTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @MockitoBean SchedulePersistenceService service;
    @MockitoBean PublicTeacherDirectory directory;
    @MockitoBean UserTokenVerifier users;

    private static final String LABEL = "Тестова А.В.";
    private static final String GROUP = "24-Бк-ПИ-01";
    private static final String DEPARTMENT = "Физика";

    @Test void portfolioIsAdditiveForAllLegacyRoutes() throws Exception {
        var teacher = new Teacher();
        teacher.setId(12L);
        teacher.setLabel(LABEL);
        teacher.setDepartment(DEPARTMENT);
        var group = new Group();
        group.setId(41L);
        group.setName(GROUP);
        group.setLevel("Бакалавриат");
        group.setCourse(2);
        group.setStudyForm("Очная");
        var lesson = new Schedule();
        lesson.setId(71L);
        lesson.setGroup(group);
        lesson.setTeacher(teacher);
        lesson.setDayWeek("Понедельник");
        lesson.setTimePeriod("08:30-10:00");
        lesson.setWeekCount(1);
        lesson.setLessonCount(1);
        lesson.setLessonType("Лекция");
        lesson.setLessonName("Механика");
        lesson.setAuditory("1-103");
        lesson.setEiosLink("https://example.org/course");
        when(service.getTeachers(null)).thenReturn(List.of(teacher));
        when(service.getTeachers(DEPARTMENT)).thenReturn(List.of(teacher));
        when(service.getTeacher(LABEL)).thenReturn(teacher);
        when(service.getTeacherSchedule(LABEL, null, null, 1)).thenReturn(List.of(lesson));
        when(service.getGroupSchedule(GROUP, null, null, 1)).thenReturn(List.of(lesson));
        when(service.getGroupSchedule(GROUP, null, "full", 1)).thenReturn(List.of(lesson));

        for (String scenario : List.of("portrait", "text", "none", "nullable")) {
            boolean nullable = scenario.equals("nullable");
            teacher.setDepartment(nullable ? null : DEPARTMENT);
            lesson.setLessonCount(nullable ? null : 1);
            String photo = scenario.equals("portrait") ? "https://example.org/photo.jpg" : null;
            boolean published = !scenario.equals("none");
            when(directory.lookup(12L, LABEL)).thenReturn(published ? new TeacherPortfolio(
                    "Тестова Анна Викторовна", photo, "Доцент", "Кафедра физики", "к.ф.-м.н.", "Описание") : null);

            var detail = read(get("/api/v1/teachers/{teacher}", LABEL));
            var search = read(get("/api/v1/teachers/search"));
            var filtered = read(get("/api/v1/teachers/search").param("department", DEPARTMENT));
            assertEquals(detail, search.at("/teachers/0"));
            assertEquals(search, filtered);
            assertEquals(published, detail.has("portfolio"));
            var legacy = ((ObjectNode) detail).deepCopy();
            legacy.remove("portfolio");
            var expected = json.createObjectNode().put("id", 12).put("label", LABEL)
                    .put("department", teacher.getDepartment());
            assertEquals(expected, legacy);
            var byTeacher = read(get("/api/v1/teachers/schedule")
                    .param("teacher", LABEL).param("weekCount", "1"));
            var byGroup = read(get("/api/v1/groups/schedule")
                    .param("group", GROUP).param("weekCount", "1"));
            var full = read(get("/api/v1/groups/schedule")
                    .param("group", GROUP).param("weekCount", "1").param("date", "full"));
            assertEquals(byTeacher, byGroup);
            assertEquals(byGroup, full);
            assertEquals(detail, byGroup.at("/schedule/0/teacher"));
            assertEquals(GROUP, byGroup.at("/schedule/0/group/name").asText());
            assertEquals(nullable ? 0 : 1, byGroup.at("/schedule/0/lessonCount").intValue());
            assertTrue(byGroup.at("/schedule/0/lessonCount").isIntegralNumber());
        }
    }

    @Test void handlesLegacyDepartmentEncodingWithoutOverridingAnExactMatch() throws Exception {
        var teacher = new Teacher();
        teacher.setId(12L);
        teacher.setLabel(LABEL);
        String escaped = org.springframework.web.util.UriUtils.encode(DEPARTMENT, java.nio.charset.StandardCharsets.UTF_8);
        when(service.getTeachers(DEPARTMENT)).thenReturn(List.of(teacher));
        var request = get("/api/v1/teachers/search").param("department", escaped);
        assertEquals(LABEL, read(request).at("/teachers/0/label").asText());

        var exact = new Teacher();
        exact.setId(99L);
        exact.setLabel("Другая И.О.");
        when(service.getTeachers(escaped)).thenReturn(List.of(exact));
        assertEquals(99, read(get("/api/v1/teachers/search")
                .param("department", escaped)).at("/teachers/0/id").asInt());
        assertTrue(read(get("/api/v1/teachers/search")
                .param("department", "100%")).get("teachers").isEmpty());
    }

    @Test void clientInfoIsOptionalAndHasNoEffectOnAuthOrData() throws Exception {
        String path = "/api/v1/teachers/search";
        when(service.getTeachers(null)).thenReturn(List.of());
        mvc.perform(get(path).param("client", "ios/1.5.2")).andExpect(status().isForbidden());
        var legacy = mvc.perform(get(path).header("Authorization", "Bearer fixture"))
                .andExpect(status().isOk()).andReturn();
        assertNull(legacy.getRequest().getAttribute(ApiClientConfiguration.ATTRIBUTE));
        var expected = legacy.getResponse().getContentAsByteArray();
        for (String[] values : List.of(new String[]{""}, new String[]{"ios"}, new String[]{"windows/1.0"},
                new String[]{"ios/1..5"}, new String[]{"ios/1.5\nuser"}, new String[]{"ios/1." + "2".repeat(500)},
                new String[]{"ios/1.5.2", "android/1.6"})) {
            var result = mvc.perform(get(path).param("client", values).header("Authorization", "Bearer fixture"))
                    .andExpect(status().isOk()).andReturn();
            assertNull(result.getRequest().getAttribute(ApiClientConfiguration.ATTRIBUTE));
            assertArrayEquals(expected, result.getResponse().getContentAsByteArray());
        }
        var result = mvc.perform(get(path + "?client=iOS/1.5.2").header("Authorization", "Bearer fixture"))
                .andExpect(status().isOk()).andReturn();
        assertEquals(new ApiClientConfiguration.ClientInfo("ios", "1.5.2"),
                result.getRequest().getAttribute(ApiClientConfiguration.ATTRIBUTE));
        assertArrayEquals(expected, result.getResponse().getContentAsByteArray());
    }

    @Test void documentsClientOnceOnlyForVersionedRoutes() {
        var search = new Operation();
        var parse = new Operation();
        var webhook = new Operation();
        var api = new OpenAPI()
                .path("/api/v1/teachers/search", new PathItem().get(search))
                .path("/api/v1/teachers/portfolio/parse", new PathItem().post(parse))
                .path("/webhook", new PathItem().post(webhook));
        var customize = new ApiClientConfiguration().apiClientParameter();
        customize.customise(api);
        customize.customise(api);
        for (var operation : List.of(search, parse)) {
            assertEquals(1, operation.getParameters().size());
            var param = operation.getParameters().getFirst();
            assertEquals("client", param.getName());
            assertEquals("query", param.getIn());
            assertEquals(Boolean.FALSE, param.getRequired());
        }
        assertNull(webhook.getParameters());
    }

    private JsonNode read(MockHttpServletRequestBuilder request) throws Exception {
        mvc.perform(request).andExpect(status().isForbidden());
        var bytes = mvc.perform(request.header("Authorization", "Bearer fixture"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        var annotated = mvc.perform(request.queryParam("client", "android/1.6"))
                .andExpect(status().isOk()).andReturn();
        assertEquals(new ApiClientConfiguration.ClientInfo("android", "1.6"),
                annotated.getRequest().getAttribute(ApiClientConfiguration.ATTRIBUTE));
        assertArrayEquals(bytes, annotated.getResponse().getContentAsByteArray());
        return json.readTree(bytes);
    }
}
