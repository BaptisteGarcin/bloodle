package bloodle;

import java.io.*;
import java.util.*;

/** What the engine needs to know about one class file: its references, its ABI and its constants. */
final class ClassInfo {
    String name;
    final Set<String> refs = new TreeSet<>();
    /** Every text in it: names of what it calls, and literals. */
    List<String> strings = new ArrayList<>();
    /** The other classes it calls, and whether one of those calls is to a main method. */
    final Set<String> calls = new TreeSet<>();
    boolean runs;
    /** What it extends and implements. */
    final List<String> parents = new ArrayList<>();
    /** The annotations on the class itself. */
    final Set<String> notes = new TreeSet<>();
    /** What a scan sees of it: its annotations and those of its members, and its parents. */
    String shape;
    String abi;
    String constants;
    /**
     * Its private fields, if it extends or implements something: one that takes the name of an inherited field
     * changes what other classes may use, though it is no part of the ABI.
     */
    String hides = "";
    /** The name of the file it was compiled from, when the class says so. */
    String source;
    /** Has `public static void main(String[])`. */
    boolean main;
    boolean springApp;

    record Field(int access, String type) {}
    final List<Field> fields = new ArrayList<>();
    int access;

    private Object[] pool;
    /** Annotations read since it was last cleared, without what the Kotlin compiler adds of its own. */
    private final List<String> noted = new ArrayList<>();
    /** Whether what only `full` needs is kept: annotations' shape, fields, strings, calls, parents. */
    private boolean full;

    static ClassInfo module(byte[] bytes) {
        ClassInfo info = new ClassInfo();
        info.name = "module-info";
        info.abi = Hash.of(new String(bytes, java.nio.charset.StandardCharsets.ISO_8859_1));
        info.constants = "";
        return info;
    }

    static ClassInfo read(byte[] bytes) throws IOException {
        ClassInfo info = new ClassInfo();
        info.parse(new DataInputStream(new ByteArrayInputStream(bytes)));
        return info;
    }

    /** With its strings, which the compiler does not need and would keep. */
    static ClassInfo full(byte[] bytes) throws IOException {
        ClassInfo info = new ClassInfo();
        info.full = true;
        info.parse(new DataInputStream(new ByteArrayInputStream(bytes)));
        return info;
    }

    private record Ref(int tag, int a, int b) {}

    private void parse(DataInputStream in) throws IOException {
        if (in.readInt() != 0xCAFEBABE) throw new IOException("not a class file");
        in.readInt();
        int n = in.readUnsignedShort();
        pool = new Object[n];
        for (int i = 1; i < n; i++) {
            int tag = in.readUnsignedByte();
            switch (tag) {
                case 1 -> pool[i] = in.readUTF();
                case 3 -> pool[i] = in.readInt();
                case 4 -> pool[i] = in.readFloat();
                case 5 -> pool[i++] = in.readLong();
                case 6 -> pool[i++] = in.readDouble();
                case 7, 8, 16, 19, 20 -> pool[i] = new Ref(tag, in.readUnsignedShort(), 0);
                case 15 -> pool[i] = new Ref(tag, in.readUnsignedByte(), in.readUnsignedShort());
                case 9, 10, 11, 12, 17, 18 -> pool[i] = new Ref(tag, in.readUnsignedShort(), in.readUnsignedShort());
                default -> throw new IOException("unknown constant pool tag " + tag);
            }
        }
        List<String> api = new ArrayList<>();
        List<String> consts = new ArrayList<>();
        access = in.readUnsignedShort();
        name = className(in.readUnsignedShort());
        String parent = className(in.readUnsignedShort());
        List<String> interfaces = new ArrayList<>();
        for (int i = in.readUnsignedShort(); i > 0; i--) interfaces.add(className(in.readUnsignedShort()));
        List<String> seen = null;
        if (full) {
            parents.add(parent);
            parents.addAll(interfaces);
            seen = new ArrayList<>(List.of((access & ~0x20) + " " + name + " " + parents));
        }
        api.add("class " + (access & ~0x20) + " " + name + " " + parent + " " + interfaces);
        boolean inherits = !interfaces.isEmpty() || !"java/lang/Object".equals(parent) && !"java/lang/Enum".equals(parent) && !"java/lang/Record".equals(parent);
        List<String> hidden = new ArrayList<>();
        for (int kind = 0; kind < 2; kind++) {
            for (int i = in.readUnsignedShort(); i > 0; i--) {
                int flags = in.readUnsignedShort();
                String called = text(in), type = text(in), member = (kind == 0 ? "field " : "method ") + flags + " " + called + " " + type;
                if (full && kind == 0) fields.add(new Field(flags, type));
                if (full) noted.clear();
                List<String> attrs = attributes(in);
                if (full && !noted.isEmpty()) seen.add(member + noted);
                if (kind == 1 && (flags & 9) == 9 && member.endsWith(" main ([Ljava/lang/String;)V")) main = true;
                if (kind == 0 && inherits && (flags & 0x0002) != 0) hidden.add(called);
                // Private members are invisible to other classes; so is a static initializer.
                if ((flags & 0x0002) != 0 || member.contains(" <clinit> ")) continue;
                api.add(member + " " + attrs);
                for (String a : attrs) if (a.startsWith("ConstantValue")) consts.add(member + a);
            }
        }
        if (full) noted.clear();
        List<String> own = attributes(in);
        if (full) {
            for (String a : noted) notes.add(a.substring(2, a.indexOf(';')));
            Collections.sort(noted);
            seen.addAll(noted);
            Collections.sort(seen);
            shape = String.join("\n", seen);
        }
        for (String a : own) if (a.contains("Lorg/springframework/boot/autoconfigure/SpringBootApplication;")) springApp = true;
        api.addAll(own);
        Collections.sort(api);
        Collections.sort(consts);
        Collections.sort(hidden);
        hides = String.join(" ", hidden);
        abi = Hash.of(String.join("\n", api));
        constants = Hash.of(String.join("\n", consts));
        for (Object o : pool) {
            if (o instanceof Ref r && r.tag == 7) addRef((String) pool[r.a]);
            // Descriptors and signatures name types that never appear as class constants.
            if (o instanceof String s && s.indexOf(';') > 0) {
                for (int at = s.indexOf('L'); at >= 0; at = s.indexOf('L', at + 1)) {
                    int end = at + 1;
                    while (end < s.length() && ";<(>".indexOf(s.charAt(end)) < 0) end++;
                    if (end < s.length()) refs.add(s.substring(at + 1, end));
                }
            }
        }
        if (full) {
            for (Object o : pool) {
                if (o instanceof String s) strings.add(s);
                if (o instanceof Ref r && r.tag == 10 && !name.equals(className(r.a))) {
                    calls.add(className(r.a));
                    if (pool[r.b] instanceof Ref what && pool[what.a].equals("main")) runs = true;
                }
            }
        }
        refs.remove(name);
        pool = null;
    }

    private void addRef(String s) {
        if (s.startsWith("[")) {
            int at = s.indexOf('L');
            if (at > 0) refs.add(s.substring(at + 1, s.length() - 1));
        } else {
            refs.add(s);
        }
    }

    private String className(int i) { return i == 0 ? "-" : (String) pool[((Ref) pool[i]).a]; }

    private String text(DataInputStream in) throws IOException { return (String) pool[in.readUnsignedShort()]; }

    /** API-relevant attributes, rendered without constant pool indexes. */
    private List<String> attributes(DataInputStream in) throws IOException {
        List<String> out = new ArrayList<>();
        for (int i = in.readUnsignedShort(); i > 0; i--) {
            String attr = text(in);
            byte[] body = in.readNBytes(in.readInt());
            DataInputStream b = new DataInputStream(new ByteArrayInputStream(body));
            StringBuilder s = new StringBuilder(attr).append(' ');
            switch (attr) {
                case "ConstantValue", "Signature", "NestHost" -> s.append(render(b.readUnsignedShort()));
                case "Exceptions", "PermittedSubclasses" -> {
                    for (int k = b.readUnsignedShort(); k > 0; k--) s.append(render(b.readUnsignedShort())).append(' ');
                }
                case "RuntimeVisibleAnnotations", "RuntimeInvisibleAnnotations" -> annotations(b, s);
                case "RuntimeVisibleParameterAnnotations", "RuntimeInvisibleParameterAnnotations" -> {
                    for (int k = b.readUnsignedByte(); k > 0; k--) { annotations(b, s); s.append('|'); }
                }
                // `@Nullable String`: checks such as NullAway look at it in the classes that use this one.
                case "RuntimeVisibleTypeAnnotations", "RuntimeInvisibleTypeAnnotations" -> {
                    for (int k = b.readUnsignedShort(); k > 0; k--) {
                        int target = b.readUnsignedByte();
                        int more = target >= 0x13 && target <= 0x15 ? 0 : target == 0x16 || target < 0x10 ? 1 : 2;
                        StringBuilder where = new StringBuilder("(").append(target);
                        for (byte x : b.readNBytes(more)) where.append(' ').append(x);
                        for (byte x : b.readNBytes(2 * b.readUnsignedByte())) where.append('.').append(x);
                        int from = s.length();
                        annotation(b, s);
                        note(s.substring(from), where + ")");
                        s.append(where).append(')');
                    }
                }
                case "AnnotationDefault" -> value(b, s);
                case "Record" -> {
                    for (int k = b.readUnsignedShort(); k > 0; k--) {
                        s.append(text(b)).append(':').append(text(b)).append(attributes(b));
                    }
                }
                case "Deprecated" -> { }
                case "SourceFile" -> { source = render(b.readUnsignedShort()); continue; }
                case "MethodParameters" -> {
                    for (int k = b.readUnsignedByte(); k > 0; k--) s.append(render(b.readUnsignedShort())).append(b.readUnsignedShort());
                }
                case "InnerClasses" -> {
                    for (int k = b.readUnsignedShort(); k > 0; k--) {
                        String inner = render(b.readUnsignedShort());
                        b.readUnsignedShort();
                        b.readUnsignedShort();
                        int flags = b.readUnsignedShort();
                        if (inner.equals(name)) s.append(flags);
                    }
                }
                default -> { continue; }
            }
            out.add(s.toString());
        }
        Collections.sort(out);
        return out;
    }

    private String render(int i) {
        Object o = i == 0 ? "" : pool[i];
        return o instanceof Ref r ? render(r.a) : String.valueOf(o);
    }

    private void annotations(DataInputStream b, StringBuilder s) throws IOException {
        for (int k = b.readUnsignedShort(); k > 0; k--) {
            int from = s.length();
            annotation(b, s);
            note(s.substring(from), "");
        }
    }

    private void note(String one, String where) {
        if (!full) return;
        if (!one.startsWith("@Lkotlin/Metadata;") && !one.startsWith("@Lkotlin/jvm/internal/") && !one.startsWith("@Lorg/jetbrains/annotations/")) noted.add(one + where);
    }

    private void annotation(DataInputStream b, StringBuilder s) throws IOException {
        s.append('@').append(text(b)).append('(');
        for (int k = b.readUnsignedShort(); k > 0; k--) { s.append(text(b)).append('='); value(b, s); s.append(','); }
        s.append(')');
    }

    private void value(DataInputStream b, StringBuilder s) throws IOException {
        int tag = b.readUnsignedByte();
        s.append((char) tag);
        switch (tag) {
            case 'e' -> s.append(text(b)).append('.').append(text(b));
            case '@' -> annotation(b, s);
            case '[' -> { for (int k = b.readUnsignedShort(); k > 0; k--) { value(b, s); s.append(';'); } }
            default -> s.append(render(b.readUnsignedShort()));
        }
    }
}
