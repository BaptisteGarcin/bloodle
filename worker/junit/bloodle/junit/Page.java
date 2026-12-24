package bloodle.junit;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;

/** The HTML report: one page, with every class, its tests, traces and output. */
final class Page {
    private static final String HEAD = """
        <!DOCTYPE html>
        <html lang="en"><head><meta charset="utf-8"><title>Test results</title><style>
        body{font:15px/1.5 system-ui,sans-serif;max-width:60rem;margin:2rem auto;padding:0 1rem;color:#1d2126;background:#fff}
        h1{font-size:1.4rem;margin:0}summary{cursor:pointer;padding:.35rem 0;border-top:1px solid #dde1e6}summary span{float:right;color:#5c6670}
        table{border-collapse:collapse;width:100%}td{padding:.15rem .5rem .15rem 0;vertical-align:top}td:last-child{text-align:right;color:#5c6670}
        pre{background:#f4f6f8;padding:.7rem;overflow:auto;font-size:13px}.failed{color:#b3261e}.passed{color:#1b7a3d}.skipped{color:#7a5b00}
        @media(prefers-color-scheme:dark){body{background:#16191d;color:#e3e7eb}pre{background:#20252b}summary{border-color:#343b43}.failed{color:#ff8a80}.passed{color:#7bd99a}.skipped{color:#e5c06b}}
        </style></head><body>
        """;

    static void write(Path dir, List<TestMain.Suite> suites) throws IOException {
        Files.createDirectories(dir);
        int tests = 0, failed = 0, skipped = 0;
        double seconds = 0;
        for (var s : suites) {
            seconds += s.seconds();
            for (var r : s.rows()) { tests++; if (r.state().equals("failed")) failed++; if (r.state().equals("skipped")) skipped++; }
        }
        StringBuilder x = new StringBuilder(HEAD);
        x.append("<h1>Test results</h1>\n<p>").append(tests).append(" tests, <span class=\"").append(failed > 0 ? "failed" : "passed").append("\">").append(failed).append(" failed</span>, ")
            .append(skipped).append(" skipped, ").append(time(seconds)).append("</p>\n");
        List<TestMain.Suite> order = new ArrayList<>(suites);
        order.sort(Comparator.comparing((TestMain.Suite s) -> !broken(s)).thenComparing(TestMain.Suite::name));
        for (var s : order) {
            x.append("<details").append(broken(s) ? " open" : "").append("><summary class=\"").append(broken(s) ? "failed" : "").append("\">").append(TestMain.escape(s.name()))
                .append("<span>").append(s.rows().size()).append(" tests, ").append(time(s.seconds())).append("</span></summary>\n<table>");
            for (var r : s.rows())
                x.append("<tr><td>").append(TestMain.escape(r.name())).append("<td class=\"").append(r.state()).append("\">").append(r.state()).append("<td>").append(time(r.seconds())).append("</tr>\n");
            x.append("</table>\n");
            for (var r : s.rows()) if (!r.trace().isEmpty()) block(x, r.name(), r.trace());
            if (!s.out().isEmpty()) block(x, "Standard output", s.out());
            if (!s.err().isEmpty()) block(x, "Standard error", s.err());
            x.append("</details>\n");
        }
        Files.writeString(dir.resolve("index.html"), x.append("</body></html>\n"));
    }

    private static boolean broken(TestMain.Suite s) { return s.rows().stream().anyMatch(r -> r.state().equals("failed")); }

    private static String time(double seconds) { return String.format(Locale.ROOT, "%.3f s", seconds); }

    private static void block(StringBuilder x, String title, String text) {
        x.append("<p>").append(TestMain.escape(title)).append("</p><pre>").append(TestMain.escape(text).replace("&#10;", "\n")).append("</pre>\n");
    }
}
