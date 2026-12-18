package dev.denismasterherobrine.argentum.launch;

public final class Threads {
    private Threads() {}

    public static int count(String step, int most) {
        int processors = Runtime.getRuntime().availableProcessors();
        int n = processors < 8 ? processors : processors * 5 / 8;
        return Math.max(1, Integer.getInteger("argentum.threads." + step, Math.min(n, most)));
    }
}
