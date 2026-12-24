package demo.core;

public final class Limits {
    public static final int MAX = 40;
    private Limits() {}
    public static int clamp(int n) { return Math.min(n, MAX); }
}
