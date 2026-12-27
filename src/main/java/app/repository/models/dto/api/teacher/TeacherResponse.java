package app.repository.models.dto.api.teacher;

import com.fasterxml.jackson.annotation.JsonInclude;

public record TeacherResponse(Long id, String label, String department,
        @JsonInclude(JsonInclude.Include.NON_NULL) TeacherPortfolio portfolio) {}
