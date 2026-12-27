package app.repository.models.dto.api.teacher;

/** Curated public directory only. Never populated from a user's account. */
public record TeacherPortfolio(String fullName, String photoUrl, String position,
                               String department, String degree, String description) {}
