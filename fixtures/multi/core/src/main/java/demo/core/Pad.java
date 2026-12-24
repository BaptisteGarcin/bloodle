package demo.core;

public class Pad {
    public String left(String s) { return " ".repeat(Limits.clamp(2)) + s; }
}
