package bloodle;

import java.io.*;
import java.lang.reflect.*;
import java.nio.file.*;
import java.util.*;
import java.util.function.Consumer;

/** JaCoCo's reports, made as its Ant task makes them for Gradle, with the project's own JaCoCo. */
final class Coverage {
    private static final String CORE = "org.jacoco.core.", REPORT = "org.jacoco.report.";

    static String run(Request req, Consumer<String> log) throws Exception {
        ClassLoader tool = Ksp.loader(req.all("tool"), null);
        Object data = tool.loadClass(CORE + "tools.ExecFileLoader").getConstructor().newInstance();
        Class<?> visitorType = tool.loadClass(REPORT + "IReportVisitor");
        List<Object> visitors = new ArrayList<>();
        List<OutputStream> open = new ArrayList<>();
        String name = "", encoding = null;
        List<Tree> classes = new ArrayList<>();
        List<File> sources = new ArrayList<>();
        List<Object> rules = new ArrayList<>();
        List<String> broken = new ArrayList<>();
        Path done = null;
        try {
            for (String s : req.all("set")) {
                String key = s.substring(0, s.indexOf('=')), value = s.substring(key.length() + 1);
                switch (key) {
                    case "name" -> name = value;
                    case "encoding" -> encoding = value;
                    case "exec" -> { if (new File(value).exists()) data.getClass().getMethod("load", File.class).invoke(data, new File(value)); }
                    case "classes" -> classes.add(new Tree(new File(value), new ArrayList<>(), new ArrayList<>()));
                    case "include" -> classes.get(classes.size() - 1).in.add(value);
                    case "exclude" -> classes.get(classes.size() - 1).out.add(value);
                    case "source" -> { if (new File(value).exists()) sources.add(new File(value)); }
                    case "rule" -> rules.add(rule(tool, value.split("\t", -1)));
                    case "limit" -> limit(rules.get(rules.size() - 1), value.split("\t", -1));
                    case "done" -> done = Path.of(value);
                    case "html" -> {
                        Object f = formatter(tool, "html.HTMLFormatter");
                        f.getClass().getMethod("setFooterText", String.class).invoke(f, "");
                        f.getClass().getMethod("setLocale", Locale.class).invoke(f, Locale.getDefault());
                        Object to = tool.loadClass(REPORT + "FileMultiReportOutput").getConstructor(File.class).newInstance(new File(value));
                        visitors.add(f.getClass().getMethod("createVisitor", tool.loadClass(REPORT + "IMultiReportOutput")).invoke(f, to));
                    }
                    case "xml", "csv" -> {
                        Object f = formatter(tool, key.equals("xml") ? "xml.XMLFormatter" : "csv.CSVFormatter");
                        Files.createDirectories(Path.of(value).getParent());
                        OutputStream to = new FileOutputStream(value);
                        open.add(to);
                        visitors.add(f.getClass().getMethod("createVisitor", OutputStream.class).invoke(f, to));
                    }
                    default -> throw new IllegalArgumentException("unknown setting " + key);
                }
            }
            if (!rules.isEmpty()) {
                Object checker = tool.loadClass(REPORT + "check.RulesChecker").getConstructor().newInstance();
                checker.getClass().getMethod("setRules", List.class).invoke(checker, rules);
                Class<?> output = tool.loadClass(REPORT + "check.IViolationsOutput");
                Object heard = Proxy.newProxyInstance(tool, new Class<?>[] {output}, (proxy, m, args) -> {
                    // Object's own methods come this way too.
                    if (m.getName().equals("onViolation")) broken.add((String) args[args.length - 1]);
                    return null;
                });
                visitors.add(checker.getClass().getMethod("createVisitor", output).invoke(checker, heard));
            }
            Object executions = data.getClass().getMethod("getExecutionDataStore").invoke(data);
            Object sessions = data.getClass().getMethod("getSessionInfoStore").invoke(data);
            Class<?> builderType = tool.loadClass(CORE + "analysis.CoverageBuilder");
            Object builder = builderType.getConstructor().newInstance();
            Object analyzer = tool.loadClass(CORE + "analysis.Analyzer").getConstructor(executions.getClass(), tool.loadClass(CORE + "analysis.ICoverageVisitor")).newInstance(executions, builder);
            Method one = analyzer.getClass().getMethod("analyzeAll", File.class);
            for (Tree t : classes) for (File f : t.files()) one.invoke(analyzer, f);
            Object bundle = builderType.getMethod("getBundle", String.class).invoke(builder, name);
            Collection<?> strange = (Collection<?>) builderType.getMethod("getNoMatchClasses").invoke(builder);
            if (!strange.isEmpty()) {
                log.accept("w: [ant:jacocoReport] Classes in bundle '" + name + "' do not match with execution data. For report generation the same class files must be used as at runtime.");
                Method called = tool.loadClass(CORE + "analysis.ICoverageNode").getMethod("getName");
                for (Object c : strange) log.accept("w: [ant:jacocoReport] Execution data for class " + called.invoke(c) + " does not match.");
            }
            Class<?> locatorType = tool.loadClass(REPORT + "ISourceFileLocator");
            Object locator = tool.loadClass(REPORT + "MultiSourceFileLocator").getConstructor(int.class).newInstance(4);
            for (File s : sources) {
                Object dir = tool.loadClass(REPORT + "DirectorySourceFileLocator").getConstructor(File.class, String.class, int.class).newInstance(s, encoding, 4);
                locator.getClass().getMethod("add", locatorType).invoke(locator, dir);
            }
            Object all = tool.loadClass(REPORT + "MultiReportVisitor").getConstructor(List.class).newInstance(visitors);
            visitorType.getMethod("visitInfo", List.class, Collection.class).invoke(all, sessions.getClass().getMethod("getInfos").invoke(sessions), executions.getClass().getMethod("getContents").invoke(executions));
            tool.loadClass(REPORT + "IReportGroupVisitor").getMethod("visitBundle", tool.loadClass(CORE + "analysis.IBundleCoverage"), locatorType).invoke(all, bundle, locator);
            visitorType.getMethod("visitEnd").invoke(all);
        } finally {
            for (OutputStream o : open) o.close();
        }
        if (!broken.isEmpty()) {
            for (String b : broken) log.accept("w: [ant:jacocoReport] " + b);
            for (String b : broken) log.accept("e: " + b);
            return "faults";
        }
        if (done != null) { Files.createDirectories(done.getParent()); Files.write(done, new byte[0]); }
        return "ok";
    }

    private static Object rule(ClassLoader tool, String[] v) throws ReflectiveOperationException {
        Object r = tool.loadClass(REPORT + "check.Rule").getConstructor().newInstance();
        Class<?> type = tool.loadClass(CORE + "analysis.ICoverageNode$ElementType");
        r.getClass().getMethod("setElement", type).invoke(r, type.getMethod("valueOf", String.class).invoke(null, v[0]));
        r.getClass().getMethod("setIncludes", String.class).invoke(r, v[1]);
        r.getClass().getMethod("setExcludes", String.class).invoke(r, v[2]);
        r.getClass().getMethod("setLimits", List.class).invoke(r, new ArrayList<>());
        return r;
    }

    private static void limit(Object rule, String[] v) throws ReflectiveOperationException {
        Object l = rule.getClass().getMethod("createLimit").invoke(rule);
        String[] names = {"setCounter", "setValue", "setMinimum", "setMaximum"};
        for (int i = 0; i < names.length; i++) if (!v[i].isEmpty()) l.getClass().getMethod(names[i], String.class).invoke(l, v[i]);
    }

    private static Object formatter(ClassLoader tool, String type) throws ReflectiveOperationException {
        Object f = tool.loadClass(REPORT + type).getConstructor().newInstance();
        f.getClass().getMethod("setOutputEncoding", String.class).invoke(f, "UTF-8");
        return f;
    }

    /** A folder of classes, or the part of it Gradle's patterns select. */
    record Tree(File root, List<String> in, List<String> out) {
        List<File> files() throws IOException {
            if (!root.exists()) return List.of();
            if (in.isEmpty() && out.isEmpty()) return List.of(root);
            try (var walk = Files.walk(root.toPath(), FileVisitOption.FOLLOW_LINKS)) {
                return walk.filter(Files::isRegularFile).filter(f -> {
                    List<String> path = new ArrayList<>();
                    for (Path p : root.toPath().relativize(f)) path.add(p.toString());
                    return (in.isEmpty() || in.stream().anyMatch(p -> matches(p, path))) && out.stream().noneMatch(p -> cuts(p, path));
                }).sorted().map(Path::toFile).toList();
            }
        }
    }

    /** An excluded folder takes all that is in it along. */
    private static boolean cuts(String pattern, List<String> path) {
        for (int n = 1; n <= path.size(); n++) if (matches(pattern, path.subList(0, n))) return true;
        return false;
    }

    static boolean matches(String pattern, List<String> path) {
        String p = pattern.replace('\\', '/');
        if (p.startsWith("/")) p = p.substring(1);
        if (p.endsWith("/")) p += "**";
        return matches(List.of(p.split("/+")), path);
    }

    private static boolean matches(List<String> pattern, List<String> path) {
        if (pattern.isEmpty()) return path.isEmpty();
        List<String> rest = pattern.subList(1, pattern.size());
        if (pattern.get(0).equals("**")) {
            for (int i = 0; i <= path.size(); i++) if (matches(rest, path.subList(i, path.size()))) return true;
            return false;
        }
        return !path.isEmpty() && word(pattern.get(0), path.get(0)) && matches(rest, path.subList(1, path.size()));
    }

    private static boolean word(String pattern, String name) {
        if (pattern.isEmpty()) return name.isEmpty();
        char c = pattern.charAt(0);
        if (c == '*') {
            for (int i = 0; i <= name.length(); i++) if (word(pattern.substring(1), name.substring(i))) return true;
            return false;
        }
        return !name.isEmpty() && (c == '?' || c == name.charAt(0)) && word(pattern.substring(1), name.substring(1));
    }
}
