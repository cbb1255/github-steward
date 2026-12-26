package com.githubsteward.account;

public final class Owner {
    private static final ThreadLocal<Long> CURRENT = new ThreadLocal<>();

    private Owner() {}

    public static long id() {
        Long id = CURRENT.get();
        if (id == null) throw new IllegalStateException("缺少账号上下文");
        return id;
    }

    static void enter(long id) { CURRENT.set(id); }
    static void clear() { CURRENT.remove(); }

    public static void run(long id, Runnable work) {
        Long previous = CURRENT.get();
        try {
            enter(id);
            work.run();
        } finally {
            if (previous == null) clear();
            else enter(previous);
        }
    }
}
