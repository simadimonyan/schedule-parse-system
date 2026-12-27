package app.service.portfolio;

import app.configuration.SecurityConfiguration;
import app.configuration.AsyncConfiguration;
import app.repository.dao.TeacherRepository;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import app.controller.api.TeacherPortfolioController;
import app.security.AdminAccess;
import app.security.TokenAuthenticationProvider;
import app.security.UserTokenVerifier;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.io.IOException;
import java.time.Duration;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(controllers = TeacherPortfolioController.class, properties = {
        "spring.config.name=teacher-tests", "schedule.access.token=client", "schedule.admin.token=operator"})
@Import({TeacherPortfolioService.class, AsyncConfiguration.class, SecurityConfiguration.class, TokenAuthenticationProvider.class,
         AdminAccess.class})
class TeacherPortfolioControllerTest {
    private static final String URL = "/api/v1/teachers/portfolio/parse";
    private static final String CLIENT = "Bearer client";
    private static final String ADMIN = "Bearer operator";
    @Autowired MockMvc mvc;
    @MockitoSpyBean TeacherPortfolioService jobs;
    @MockitoBean TeacherRepository teachers;
    @MockitoBean UserTokenVerifier users;

    @Test void bothCredentialsAreRequiredForLaunchAndStatus() throws Exception {
        mvc.perform(post(URL).header("X-Admin-Token", ADMIN)).andExpect(status().isForbidden());
        mvc.perform(post(URL).header("Authorization", CLIENT)).andExpect(status().isForbidden());
        mvc.perform(get(URL).header("Authorization", CLIENT)).andExpect(status().isForbidden());
        mvc.perform(post(URL).header("Authorization", CLIENT).header("X-Admin-Token", "Bearer wrong"))
                .andExpect(status().isForbidden());
        when(users.verify("teacher")).thenReturn(Optional.of(Set.of("teacher")));
        mvc.perform(post(URL).header("Authorization", CLIENT).header("X-User-Token", "teacher"))
                .andExpect(status().isForbidden());
        verify(jobs, never()).loadAndPersistPortfolios();
    }

    @Test void disabledWithoutS3OrBundledModel() throws Exception {
        mvc.perform(post(URL).header("Authorization", CLIENT).header("X-Admin-Token", ADMIN))
                .andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.state").value("DISABLED"));
        verify(jobs, never()).run();
    }

    @Test void runOnceThenReturnCountersAndAllowRetryAfterFailure() throws Exception {
        when(users.verify("dispatcher")).thenReturn(Optional.of(Set.of(AdminAccess.DISPATCHER)));
        doReturn(true).when(jobs).ready();
        var gate = new CountDownLatch(1);
        doAnswer(invocation -> {
            if (!gate.await(10, TimeUnit.SECONDS)) throw new IOException();
            return new TeacherPortfolioService.Result(5, 3, 2);
        }).doThrow(new IOException("private input")).doReturn(new TeacherPortfolioService.Result(6, 4, 3)).when(jobs).run();
        try {
            mvc.perform(post(URL).header("Authorization", CLIENT).header("X-User-Token", "Bearer dispatcher"))
                    .andExpect(status().isAccepted()).andExpect(jsonPath("$.state").value("RUNNING"));
            mvc.perform(post(URL).header("Authorization", CLIENT).header("X-Admin-Token", ADMIN))
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.state").value("RUNNING"));
        } finally {
            gate.countDown();
        }
        waitFor(TeacherPortfolioService.State.SUCCEEDED);
        mvc.perform(get(URL).header("Authorization", CLIENT).header("X-Admin-Token", ADMIN))
                .andExpect(status().isOk()).andExpect(jsonPath("$.state").value("SUCCEEDED"))
                .andExpect(jsonPath("$.result.teachers").value(5)).andExpect(jsonPath("$.result.profiles").value(3))
                .andExpect(jsonPath("$.result.photos").value(2)).andExpect(jsonPath("$.finishedAt").isNotEmpty());
        verify(jobs, times(1)).run();
        assertTrue(jobs.loadAndPersistPortfolios().accepted());
        waitFor(TeacherPortfolioService.State.FAILED);
        assertNull(jobs.status().result());
        assertTrue(jobs.loadAndPersistPortfolios().accepted());
        waitFor(TeacherPortfolioService.State.SUCCEEDED);
        assertEquals(4, jobs.status().result().profiles());
    }

    private void waitFor(TeacherPortfolioService.State expected) {
        await().atMost(Duration.ofSeconds(4)).until(() -> jobs.status().state() == expected);
    }
}
