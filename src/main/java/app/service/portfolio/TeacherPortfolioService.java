package app.service.portfolio;

import app.configuration.S3PortfolioSync;
import app.repository.dao.TeacherRepository;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jsoup.Jsoup;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.time.Instant;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

/** Сбор и публикация портфолио ИМСИТ по справочнику преподавателей расписания. */
@Slf4j
@Service
public class TeacherPortfolioService {
    private final TeacherRepository teachers;
    private final ObjectMapper json;
    private final S3PortfolioSync sync;
    private final Executor executor;
    private volatile Status status = new Status(State.IDLE, null, null, null);

    public enum State { DISABLED, IDLE, RUNNING, SUCCEEDED, FAILED }
    public record Status(State state, Instant startedAt, Instant finishedAt, Result result) {}
    public record Start(boolean accepted, Status status) {}

    public record Result(int teachers, int profiles, int photos) {}
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Entry(long id, String label, boolean published, ImsitIndex.Profile portfolio, String photo) {}
    record Report(long id, String label, URI source, String status) {}

    public TeacherPortfolioService(TeacherRepository teachers, ObjectMapper json, @Nullable S3PortfolioSync sync,
                                   @Qualifier("taskExecutor") Executor executor) {
        this.teachers = teachers;
        this.json = json;
        this.sync = sync;
        this.executor = executor;
    }

    boolean ready() {
        return sync != null && PortfolioPortraits.available();
    }

    public Status status() {
        return ready() ? status : new Status(State.DISABLED, null, null, null);
    }

    // Reserve the only active import before dispatch, so parallel HTTP and cron calls cannot both start.
    public synchronized Start loadAndPersistPortfolios() {
        var current = status();
        if (current.state() == State.DISABLED || current.state() == State.RUNNING) return new Start(false, current);
        var running = new Status(State.RUNNING, Instant.now(), null, null);
        status = running;
        try {
            executor.execute(() -> {
                try {
                    var result = run();
                    status = new Status(State.SUCCEEDED, running.startedAt(), Instant.now(), result);
                } catch (Exception | LinkageError error) {
                    if (error instanceof InterruptedException) Thread.currentThread().interrupt();
                    log.warn("Teacher portfolio import failed ({})", error.getClass().getSimpleName());
                    status = new Status(State.FAILED, running.startedAt(), Instant.now(), null);
                }
            });
        } catch (RejectedExecutionException e) {
            status = new Status(State.FAILED, running.startedAt(), Instant.now(), null);
            return new Start(false, status);
        }
        return new Start(true, running);
    }

    Result run() throws Exception {
        var roster = teachers.findAll().stream().map(t -> new ImsitIndex.Teacher(t.getId(), t.getLabel())).toList();
        if (roster.isEmpty()) throw new IOException("Empty teacher roster");
        var reader = new PortfolioPortraits();
        var html = new String(fetch(ImsitIndex.PAGE, 3_000_000), StandardCharsets.UTF_8);
        return publish(ImsitIndex.match(roster, ImsitIndex.parse(html)), card -> download(card, reader));
    }

    @FunctionalInterface
    interface PortraitReader {
        PortfolioPortraits.Result read(ImsitIndex.Card card) throws IOException, InterruptedException;
    }

    Result publish(List<ImsitIndex.Match> matches, PortraitReader reader) throws Exception {
        long started = System.nanoTime();
        var entries = new ArrayList<Entry>();
        var report = new ArrayList<Report>();
        var photos = new HashMap<String, byte[]>();
        var duplicates = new HashSet<String>();
        int total = 0, errors = 0;
        var sha = MessageDigest.getInstance("SHA-256");
        for (var match : matches) {
            if (Thread.interrupted()) throw new InterruptedException();
            if (System.nanoTime() - started > TimeUnit.MINUTES.toNanos(30)) throw new IOException("Import timed out");
            var t = match.teacher();
            var card = match.card();
            if (card == null) {
                report.add(new Report(t.id(), t.label(), null, match.status()));
                continue;
            }
            var result = card.pdf() == null ? new PortfolioPortraits.Result("no_pdf") : reader.read(card);
            if ("download_error".equals(result.status())) errors++;
            if ("restricted".equals(result.status()) || "uncertain_portrait".equals(result.status())) {
                var previous = sync.previousPhoto(t.id(), t.label(), card.profile().fullName(), card.pdf());
                if (previous != null) result = new PortfolioPortraits.Result("photo", previous);
            }
            String key = null;
            if (result.jpeg() != null) {
                key = HexFormat.of().formatHex(sha.digest(result.jpeg()));
                if (photos.putIfAbsent(key, result.jpeg()) != null) duplicates.add(key);
                else total += result.jpeg().length;
                if (total > 32 * 1024 * 1024) throw new IOException("Photo budget exceeded");
            }
            entries.add(new Entry(t.id(), t.label(), true, card.profile(), key));
            report.add(new Report(t.id(), t.label(), card.pdf(), result.status()));
        }
        if (!duplicates.isEmpty()) {
            duplicates.forEach(photos::remove);
            var rejected = new HashSet<Long>();
            entries.replaceAll(e -> {
                if (!duplicates.contains(e.photo())) return e;
                rejected.add(e.id());
                return new Entry(e.id(), e.label(), true, e.portfolio(), null);
            });
            report.replaceAll(r -> rejected.contains(r.id())
                    ? new Report(r.id(), r.label(), r.source(), "duplicate_photo") : r);
        }
        if (entries.isEmpty() || photos.isEmpty() || errors * 4 > entries.size())
            throw new IOException("Insufficient results, keeping previous portfolio directory");
        sync.publish(json.writeValueAsBytes(entries), json.writeValueAsBytes(report), photos);
        return new Result(matches.size(), entries.size(), photos.size());
    }

    private static final class Refused extends IOException {}

    // Only the public index and its allowlisted PDF links are fetched. Never send API or S3 credentials.
    private static byte[] fetch(URI url, int limit) throws IOException {
        if (!url.equals(ImsitIndex.PAGE) && !url.equals(ImsitIndex.pdfLink(url.toString())))
            throw new IOException("Unexpected portfolio address");
        var response = Jsoup.connect(url.toASCIIString()).followRedirects(false)
                .ignoreContentType(true).ignoreHttpErrors(true).timeout(25_000).maxBodySize(limit + 1).execute();
        int code = response.statusCode();
        if (code == 403 || code == 429) throw new Refused();
        if (code != 200) throw new IOException("HTTP " + code);
        byte[] bytes = response.bodyAsBytes();
        if (bytes.length > limit) throw new IOException("Response too large");
        return bytes;
    }

    private static PortfolioPortraits.Result download(ImsitIndex.Card card, PortfolioPortraits reader)
            throws IOException, InterruptedException {
        Thread.sleep(600);
        byte[] pdf;
        try {
            pdf = fetch(card.pdf(), 12 * 1024 * 1024);
            if (pdf.length < 5 || !new String(pdf, 0, 5, StandardCharsets.US_ASCII).equals("%PDF-"))
                throw new IOException("Expected PDF");
        } catch (Refused e) {
            throw e;
        } catch (IOException e) {
            return new PortfolioPortraits.Result("download_error");
        }
        try {
            return reader.read(pdf, card.profile().fullName());
        } catch (IOException | RuntimeException e) {
            // One damaged document must not prevent importing the remaining teachers.
            return new PortfolioPortraits.Result("unreadable");
        }
    }
}
