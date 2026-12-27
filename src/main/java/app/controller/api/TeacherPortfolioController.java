package app.controller.api;

import app.repository.models.dto.api.auth.AdminToken;
import app.security.AdminAccess;
import app.service.portfolio.TeacherPortfolioService;
import app.service.portfolio.TeacherPortfolioService.Status;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/teachers/portfolio/parse")
public class TeacherPortfolioController {
    private final TeacherPortfolioService portfolioService;
    private final AdminAccess access;

    public TeacherPortfolioController(TeacherPortfolioService portfolioService, AdminAccess access) {
        this.portfolioService = portfolioService;
        this.access = access;
    }

    @PostMapping
    public ResponseEntity<Status> parse(@RequestHeader(value = "X-Admin-Token", required = false) String token,
                                        @RequestHeader(value = AdminAccess.HEADER, required = false) String user) {
        if (!allowed(token, user)) return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        var start = portfolioService.loadAndPersistPortfolios();
        if (start.accepted()) return ResponseEntity.accepted().body(start.status());
        var code = start.status().state() != TeacherPortfolioService.State.RUNNING
                ? HttpStatus.SERVICE_UNAVAILABLE : HttpStatus.CONFLICT;
        return ResponseEntity.status(code).body(start.status());
    }

    @GetMapping
    public ResponseEntity<Status> status(@RequestHeader(value = "X-Admin-Token", required = false) String token,
                                         @RequestHeader(value = AdminAccess.HEADER, required = false) String user) {
        if (!allowed(token, user)) return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        return ResponseEntity.ok(portfolioService.status());
    }

    private boolean allowed(String token, String user) {
        var admin = token != null && token.startsWith("Bearer ") && !token.substring(7).isBlank()
                ? new AdminToken(token) : null;
        return access.allowed(admin, user, AdminAccess.DISPATCHER);
    }
}
