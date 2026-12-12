package fixture;

import guards.Access;
import jobs.Enqueue;
import net.minecraftforge.fml.common.thread.SidedThreadGroups;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

public final class ThreadMatrix {
    private static final InheritableThreadLocal<Object> TOKEN = new InheritableThreadLocal<>();
    private static final String[] MODES = {"ordinary", "name-only", "client", "server", "child", "inherited"};

    private static void check(boolean condition) {
        if (!condition) throw new AssertionError();
    }

    private static void join(Thread t) {
        try {
            t.join(8000);
        } catch (InterruptedException ex) {
            throw new AssertionError(ex);
        }
        check(!t.isAlive());
    }

    private static void start(Thread t) {
        AtomicReference<Throwable> failure = new AtomicReference<>();
        t.setUncaughtExceptionHandler((worker, problem) -> failure.set(problem));
        t.start();
        join(t);
        if (failure.get() != null) throw new AssertionError(failure.get());
    }

    private static void launch(boolean server, Runnable body) {
        CountDownLatch started = new CountDownLatch(1);
        AtomicReference<Thread> worker = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        AtomicInteger entries = new AtomicInteger();
        Thread caller = Thread.currentThread();
        Object token = TOKEN.get();
        Enqueue.submit(server, () -> {
            try {
                Thread current = Thread.currentThread();
                check(entries.incrementAndGet() == 1);
                worker.set(current);
                started.countDown();
                check(current != caller);
                check(current.getThreadGroup() == (server ? SidedThreadGroups.SERVER : SidedThreadGroups.CLIENT));
                check(current.isDaemon() == caller.isDaemon() && current.getPriority() == caller.getPriority());
                check(current.getContextClassLoader() == caller.getContextClassLoader());
                check(TOKEN.get() == token);
                check(Access.mask() == (server ? 37 : 26));
                TOKEN.set(new Object());
                body.run();
            } catch (Throwable problem) {
                failure.set(problem);
            }
        });
        try {
            check(started.await(8, TimeUnit.SECONDS));
        } catch (InterruptedException ex) {
            throw new AssertionError(ex);
        }
        join(worker.get());
        check(entries.get() == 1 && TOKEN.get() == token);
        if (failure.get() != null) throw new AssertionError(failure.get());
    }

    private static Thread source(int mode, Runnable body) {
        switch (mode) {
            case 0: return new Thread(body);
            case 1: return new Thread(new ThreadGroup("SERVER"), body);
            case 2: return SidedThreadGroups.CLIENT.newThread(body);
            case 3: return SidedThreadGroups.SERVER.newThread(body);
            case 4: return new Thread(new ThreadGroup(SidedThreadGroups.SERVER, "child"), body);
            case 5:
                AtomicReference<Thread> child = new AtomicReference<>();
                start(SidedThreadGroups.SERVER.newThread(() -> child.set(new Thread(body))));
                return child.get();
            default: throw new AssertionError();
        }
    }

    private static void row(int mode, boolean daemon, int priority, boolean first, boolean second) {
        int expected = (mode == 3 || mode == 5) ? 37 : 26;
        StringBuilder trace = new StringBuilder();
        Thread caller = source(mode, () -> {
            TOKEN.set(new Object());
            check(Access.mask() == expected);
            trace.append(Access.mask());
            launch(first, () -> {
                trace.append('>').append(Access.mask());
                launch(second, () -> trace.append('>').append(Access.mask()));
                check(Access.mask() == (first ? 37 : 26));
            });
            check(Access.mask() == expected);
            TOKEN.remove();
        });
        caller.setDaemon(daemon);
        caller.setPriority(priority);
        start(caller);
        check(trace.toString().equals(expected + ">" + (first ? 37 : 26) + ">" + (second ? 37 : 26)));
        System.out.println("THREAD|" + MODES[mode] + "|" + daemon + "|" + priority + "|" + trace);
    }

    public static void main(String[] args) {
        check(System.getProperty("java.specification.version").equals(args[0]));
        boolean[] states = {false, true};
        for (int mode = 0; mode < MODES.length; mode++)
            for (boolean daemon : states)
                for (int priority : new int[]{3, 6})
                    for (boolean first : states)
                        for (boolean second : states)
                            row(mode, daemon, priority, first, second);
    }
}
