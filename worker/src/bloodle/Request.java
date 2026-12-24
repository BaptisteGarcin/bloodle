package bloodle;

import java.io.*;
import java.util.*;

/** One request: `key<TAB>value` lines up to a blank line. A key may repeat. */
final class Request {
    private final Map<String, List<String>> fields = new HashMap<>();

    static Request read(BufferedReader in) throws IOException {
        Request r = new Request();
        boolean any = false;
        for (String line; (line = in.readLine()) != null && !line.isEmpty(); any = true) {
            int tab = line.indexOf('\t');
            if (tab < 0) throw new IOException("malformed request line: " + line);
            r.fields.computeIfAbsent(line.substring(0, tab), k -> new ArrayList<>()).add(line.substring(tab + 1));
        }
        return any ? r : null;
    }

    List<String> all(String key) { return fields.getOrDefault(key, List.of()); }

    String get(String key) {
        List<String> v = all(key);
        if (v.isEmpty()) throw new IllegalArgumentException("missing field: " + key);
        return v.get(0);
    }

    String get(String key, String fallback) { return all(key).isEmpty() ? fallback : get(key); }

    List<File> files(String key) { return all(key).stream().map(File::new).toList(); }
}
