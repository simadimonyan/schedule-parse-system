package app.service.portfolio;

import org.jsoup.Jsoup;

import java.io.IOException;
import java.net.URI;
import java.util.*;
import java.util.regex.Pattern;

final class ImsitIndex {
    static final URI PAGE = URI.create("https://imsit.ru/portfolio/");
    private static final Pattern FILE = Pattern.compile(
            "(?i)https://imsit\\.ru/wp-content/uploads/[0-9]{4}/[0-9]{2}/[\\p{L}\\p{N}_.–-]+\\.pdf");
    private static final Pattern DEGREE = Pattern.compile("(?iU)^(?:[кд]\\.|канд\\.|кандидат\\b|доктор\\b)");
    private static final String WORD = "([а-я]+(?:-[а-я]+)*)";
    private static final Pattern FULL = Pattern.compile(WORD + " " + WORD + " " + WORD);
    private static final Pattern INITIALS = Pattern.compile(WORD + " ([а-я])\\.? *([а-я])\\.?");
    private static final Pattern SPACES = Pattern.compile("(?U)\\s+");

    record Teacher(long id, String label) {}
    record Profile(String fullName, String department, String position, String degree) {}
    record Card(Profile profile, URI pdf) {}
    record Match(Teacher teacher, Card card, String status) {}

    private ImsitIndex() {}

    static String normalize(String value) {
        return SPACES.matcher(value.toLowerCase(Locale.ROOT).replace('ё', 'е')).replaceAll(" ").trim();
    }

    static URI pdfLink(String href) {
        try {
            URI resolved = PAGE.resolve(href);
            if (FILE.matcher(resolved.toString()).matches()) return resolved;
        } catch (IllegalArgumentException ignored) {
            // A malformed link still permits a text-only profile.
        }
        return null;
    }

    static List<Card> parse(String html) throws IOException {
        var page = Jsoup.parse(html);
        var tabs = page.select(".entry-content .files__pages > .files__tab");
        var grids = page.select(".entry-content .files > .files__grid");
        if (tabs.isEmpty() || tabs.size() != grids.size()) throw new IOException("Unexpected department layout");
        var cards = new ArrayList<Card>();
        for (int i = 0; i < tabs.size(); i++) {
            String department = tabs.get(i).text();
            var links = grids.get(i).select("a.files__file");
            if (department.isBlank() || links.isEmpty()) throw new IOException("Empty department");
            for (var link : links) {
                String[] fields = link.text().split(" [–—-] ", 2);
                var titles = new ArrayList<String>();
                var degrees = new ArrayList<String>();
                if (fields.length == 2) {
                    for (String role : fields[1].split(", ")) {
                        if (DEGREE.matcher(role).find()) degrees.add(role);
                        else titles.add(role);
                    }
                }
                var profile = new Profile(fields[0], department,
                        titles.isEmpty() ? null : String.join(", ", titles),
                        degrees.isEmpty() ? null : String.join(", ", degrees));
                cards.add(new Card(profile, pdfLink(link.attr("href"))));
            }
        }
        return cards;
    }

    static List<String> keys(String label) {
        String name = normalize(label);
        var full = FULL.matcher(name);
        if (full.matches()) return List.of(name, full.group(1) + " " + full.group(2).charAt(0) + "." + full.group(3).charAt(0) + ".");
        var shortName = INITIALS.matcher(name);
        if (shortName.matches()) return List.of(shortName.group(1) + " " + shortName.group(2) + "." + shortName.group(3) + ".");
        return List.of();
    }

    static List<Match> match(List<Teacher> teachers, List<Card> cards) throws IOException {
        var byName = new HashMap<String, List<Card>>();
        for (var card : cards) {
            for (String key : keys(card.profile.fullName)) {
                byName.computeIfAbsent(key, k -> new ArrayList<>()).add(card);
            }
        }
        var ids = new HashSet<Long>();
        var names = new HashMap<String, Integer>();
        for (var teacher : teachers) {
            if (teacher.id <= 0 || teacher.label == null || !ids.add(teacher.id)) throw new IOException("Invalid roster");
            var keys = keys(teacher.label);
            if (!keys.isEmpty()) names.merge(keys.getFirst(), 1, Integer::sum);
        }
        var results = new ArrayList<Match>();
        for (var teacher : teachers) {
            var keys = keys(teacher.label);
            var options = keys.isEmpty() ? null : byName.get(keys.getFirst());
            if (options == null) results.add(new Match(teacher, null, "unmatched"));
            else if (options.size() != 1 || names.get(keys.getFirst()) > 1) results.add(new Match(teacher, null, "ambiguous"));
            else if (!FULL.matcher(normalize(options.getFirst().profile.fullName)).matches())
                results.add(new Match(teacher, null, "incomplete_name"));
            else results.add(new Match(teacher, options.getFirst(), null));
        }
        return results;
    }
}
