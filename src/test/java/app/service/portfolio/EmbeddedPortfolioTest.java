package app.service.portfolio;

import app.configuration.S3PortfolioSync;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.io.IOException;
import java.net.URI;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class EmbeddedPortfolioTest {
    private static final String NAME = "Семёнова Анна Ивановна";
    private static final String HTML = """
        <article class="entry-content"><div class="files">
          <div class="files__pages"><span class="files__tab">Кафедра ИТ</span><span class="files__tab">Дизайн</span></div>
          <div class="files__grid"><a class="files__file" href="/wp-content/uploads/2026/01/test.pdf">
            Семёнова Анна Ивановна – к.т.н., доцент</a></div>
          <div class="files__grid"><a class="files__file" href="https://other.invalid/test.pdf">
            Другая Алина Игоревна — преподаватель</a></div>
        </div></article>""";

    @Test void extractsRolesAndOnlyAllowsImsitUploads() throws Exception {
        var cards = ImsitIndex.parse(HTML);
        assertEquals(2, cards.size());
        var degree = ImsitIndex.parse(HTML.replace("к.т.н.", "кандидат искусствоведения"));
        assertEquals("кандидат искусствоведения", degree.getFirst().profile().degree());
        assertEquals(new ImsitIndex.Profile(NAME, "Кафедра ИТ", "доцент", "к.т.н."), cards.getFirst().profile());
        assertEquals(URI.create("https://imsit.ru/wp-content/uploads/2026/01/test.pdf"), cards.getFirst().pdf());
        assertNull(cards.getLast().pdf());
        assertNull(ImsitIndex.pdfLink("https://imsit.ru@other.invalid/wp-content/uploads/2026/01/x.pdf"));
        assertNull(ImsitIndex.pdfLink("/wp-content/uploads/2026/01/x.pdf?extra=1"));
        assertNull(ImsitIndex.pdfLink("http://imsit.ru/wp-content/uploads/2026/01/a.pdf"));
        assertThrows(IOException.class, () -> ImsitIndex.parse(HTML.replaceFirst("files__tab", "other")));
    }

    @Test void rejectsDuplicateNamesAndIds() throws Exception {
        var a = new ImsitIndex.Teacher(1, "Семенова А. И.");
        var b = new ImsitIndex.Teacher(2, "Семёнова А.И.");
        var cards = ImsitIndex.parse(HTML);
        assertEquals(NAME, ImsitIndex.match(List.of(a), cards).getFirst().card().profile().fullName());
        assertTrue(ImsitIndex.match(List.of(a,b), cards).stream().allMatch(m -> "ambiguous".equals(m.status())));
        assertEquals("ambiguous", ImsitIndex.match(List.of(a),
                List.of(cards.getFirst(), cards.getFirst())).getFirst().status());
        assertThrows(IOException.class, () -> ImsitIndex.match(List.of(a,a), cards));
        assertTrue(ImsitIndex.keys("Семёнова А.").isEmpty());
    }

    @Test void checksTheEntireNameInTheHeading() {
        assertTrue(PortfolioPortraits.mentionsName("Семё нова Анна\nИвановна,", NAME));
        assertTrue(PortfolioPortraits.mentionsName("Портфолио Семеновой Анны Ивановны", NAME));
        assertFalse(PortfolioPortraits.mentionsName("Семёнова Анна Игоревна", NAME));
        assertFalse(PortfolioPortraits.mentionsName("Дуброва-Семенова Анна Ивановна", NAME));
        assertFalse(PortfolioPortraits.mentionsName("x".repeat(701) + " " + NAME, NAME));
    }

    private static ImsitIndex.Match match(long id) {
        var profile = new ImsitIndex.Profile(NAME, "Кафедра ИТ", "доцент", null);
        var card = new ImsitIndex.Card(profile, ImsitIndex.pdfLink("/wp-content/uploads/2026/01/" + id + ".pdf"));
        return new ImsitIndex.Match(new ImsitIndex.Teacher(id, "Семенова А.И."), card, null);
    }

    @Test void excludesRepeatedPortraitsAndRetainsTheWireFormat() throws Exception {
        var sync = mock(S3PortfolioSync.class);
        var json = new ObjectMapper();
        var importer = new TeacherPortfolioService(null, json, sync, Runnable::run);
        var result = importer.publish(List.of(match(1), match(2), match(3)), card ->
                new PortfolioPortraits.Result("photo", new byte[]{(byte) (card.pdf().getPath().endsWith("3.pdf") ? 2 : 1)}));
        assertEquals(new TeacherPortfolioService.Result(3, 3, 1), result);
        var manifest = ArgumentCaptor.forClass(byte[].class);
        var report = ArgumentCaptor.forClass(byte[].class);
        verify(sync).publish(manifest.capture(), report.capture(), argThat(map -> map.size() == 1));
        var data = json.readTree(manifest.getValue());
        assertFalse(data.get(0).has("photo"));
        assertFalse(data.get(1).has("photo"));
        assertEquals(64, data.get(2).get("photo").asText().length());
        assertEquals(NAME, data.at("/2/portfolio/fullName").asText());
        assertTrue(data.at("/2/published").asBoolean());
        assertEquals("duplicate_photo", json.readTree(report.getValue()).at("/1/status").asText());
    }

    @Test void onlyReusesAnExistingVerifiedPhotoForTheSameSource() throws Exception {
        var sync = mock(S3PortfolioSync.class);
        var importer = new TeacherPortfolioService(null, new ObjectMapper(), sync, Runnable::run);
        var item = match(1);
        when(sync.previousPhoto(1, item.teacher().label(), NAME, item.card().pdf())).thenReturn(new byte[]{1});
        var result = importer.publish(List.of(item), card -> new PortfolioPortraits.Result("restricted"));
        assertEquals(1, result.photos());
        assertThrows(IOException.class, () -> importer.publish(List.of(item),
                card -> new PortfolioPortraits.Result("name_mismatch")));
        verify(sync, times(1)).previousPhoto(anyLong(), anyString(), anyString(), any());
    }

    @Test void neverPublishesAnEmptyOrInterruptedImport() {
        var sync = mock(S3PortfolioSync.class);
        var importer = new TeacherPortfolioService(null, new ObjectMapper(), sync, Runnable::run);
        assertThrows(IOException.class, () -> importer.publish(List.of(match(1)),
                card -> new PortfolioPortraits.Result("uncertain_image")));
        assertThrows(IOException.class, () -> importer.publish(List.of(match(1), match(2)),
                card -> card.pdf().getPath().endsWith("1.pdf") ? new PortfolioPortraits.Result("photo", new byte[]{1})
                        : new PortfolioPortraits.Result("download_error")));
        assertThrows(InterruptedException.class, () -> importer.publish(List.of(match(1)),
                card -> { throw new InterruptedException(); }));
        verifyNoInteractions(sync);
    }
}
