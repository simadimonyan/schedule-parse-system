package app.controller.api;

import app.configuration.PublicTeacherDirectory;
import app.repository.dao.TeacherRepository;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;

/** Image widgets do not send the app token. Only the active public portrait may be read. */
@RestController
public class TeacherPhotoController {
    private final PublicTeacherDirectory directory;
    private final TeacherRepository teachers;

    public TeacherPhotoController(PublicTeacherDirectory directory, TeacherRepository teachers) {
        this.directory = directory;
        this.teachers = teachers;
    }

    @GetMapping(value = PublicTeacherDirectory.PHOTO_PATH + "{id}/{key}.jpg", produces = MediaType.IMAGE_JPEG_VALUE)
    public ResponseEntity<byte[]> photo(@PathVariable("id") long id, @PathVariable("key") String key) {
        var portrait = directory.photo(id, key);
        if (portrait == null || teachers.findById(id).filter(t -> portrait.label().equals(t.getLabel())).isEmpty()) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok()
                .cacheControl(CacheControl.maxAge(Duration.ofMinutes(10)).cachePublic().mustRevalidate())
                .eTag("\"" + key + "\"")
                .contentType(MediaType.IMAGE_JPEG)
                .body(portrait.bytes());
    }
}
