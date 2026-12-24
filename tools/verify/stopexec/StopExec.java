// THE STOP THREAD: ONE THREAD, IN ORDER, AND A THREAD MADE BEFORE THE FIRST STOP (2026-12-25).
//
// The tree's stopExec was ThreadPoolExecutor(1, 5, 60 s, unbounded LinkedBlockingQueue).
// The file's own comment says maximumPoolSize = 5 is dead config because an unbounded
// queue's offer() never fails, so execute() never reaches addWorker. This harness runs the
// real shapes and measures it instead of asserting it: how many threads exist, whether the
// work runs in submission order, and whether a thread exists before the first task.
//
//   run.sh                 tree shape: ALL PASS
//   EV_NEG=<name>          must FAIL:
//                          two       (core 2 -- two stop threads, stops can overtake)
//                          noprestart(the thread is made on the first task, not before it)
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

public class StopExec {
    static int fails = 0;
    static void check(String what, boolean ok, String detail) {
        if (ok) System.out.println("ok   " + what);
        else { fails++; System.out.println("FAIL " + what + "  " + detail); }
    }
    static ThreadFactory factory(AtomicInteger made) {
        return r -> {
            made.incrementAndGet();
            Thread t = new Thread(r, "TtsStop");
            t.setDaemon(true);
            return t;
        };
    }
    static ThreadPoolExecutor tree(AtomicInteger made) {
        ThreadPoolExecutor e = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
            new LinkedBlockingQueue<Runnable>(), factory(made));
        e.prestartCoreThread();
        return e;
    }
    static ThreadPoolExecutor before(AtomicInteger made) {
        ThreadPoolExecutor e = new ThreadPoolExecutor(1, 5, 60L, TimeUnit.SECONDS,
            new LinkedBlockingQueue<Runnable>(), factory(made));
        e.prestartCoreThread();
        return e;
    }
    static List<String> run(ThreadPoolExecutor e, int n) throws Exception {
        List<String> order = Collections.synchronizedList(new ArrayList<>());
        for (int i = 0; i < n; i++) {
            final int k = i;
            e.execute(() -> order.add(k + "@" + Thread.currentThread().getName()));
        }
        e.shutdown();
        e.awaitTermination(30, TimeUnit.SECONDS);
        return order;
    }
    static void judge(String label, ThreadPoolExecutor e, AtomicInteger made, boolean wantThreadBefore) throws Exception {
        boolean threadBefore = made.get() > 0;
        check(label + ": a thread exists before the first task", threadBefore == wantThreadBefore,
              "made=" + made.get() + " wanted=" + wantThreadBefore);
        List<String> order = run(e, 500);
        check(label + ": every task ran", order.size() == 500, "ran=" + order.size());
        Set<String> threads = new TreeSet<>();
        for (String s : order) threads.add(s.substring(s.indexOf('@') + 1));
        check(label + ": one thread did all of it", threads.size() == 1, "threads=" + threads);
        boolean fifo = true;
        for (int i = 0; i < order.size(); i++) if (!order.get(i).startsWith(i + "@")) { fifo = false; break; }
        check(label + ": submission order", fifo, "first few=" + order.subList(0, Math.min(5, order.size())));
        check(label + ": never grew past one thread", made.get() == 1, "threads made=" + made.get());
    }
    public static void main(String[] a) throws Exception {
        String neg = a.length > 0 ? a[0] : "";
        if (neg.equals("two")) {
            AtomicInteger made = new AtomicInteger();
            ThreadPoolExecutor e = new ThreadPoolExecutor(2, 2, 0L, TimeUnit.MILLISECONDS,
                new LinkedBlockingQueue<Runnable>(), factory(made));
            e.prestartCoreThread();
            judge("neg two", e, made, true);
        } else if (neg.equals("noprestart")) {
            AtomicInteger made = new AtomicInteger();
            ThreadPoolExecutor e = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
                new LinkedBlockingQueue<Runnable>(), factory(made));
            judge("neg noprestart", e, made, true);
        } else if (!neg.isEmpty()) {
            System.out.println("unknown EV_NEG " + neg); System.exit(2);
        } else {
            AtomicInteger m1 = new AtomicInteger();
            judge("before (1,5,60s)", before(m1), m1, true);
            AtomicInteger m2 = new AtomicInteger();
            judge("tree (1,1,0ms)", tree(m2), m2, true);
            AtomicInteger m3 = new AtomicInteger();
            ExecutorService single = Executors.newSingleThreadExecutor(factory(m3));
            check("newSingleThreadExecutor: no thread before the first task", m3.get() == 0, "made=" + m3.get());
            List<String> order = Collections.synchronizedList(new ArrayList<>());
            for (int i = 0; i < 500; i++) { final int k = i; single.execute(() -> order.add(k + "@" + Thread.currentThread().getName())); }
            single.shutdown(); single.awaitTermination(30, TimeUnit.SECONDS);
            check("newSingleThreadExecutor: one thread, in order", order.size() == 500 && order.get(0).startsWith("0@") && m3.get() == 1,
                  "ran=" + order.size() + " made=" + m3.get());
        }
        System.out.println(fails == 0 ? "RESULT fails=0" : "RESULT fails=" + fails);
        System.exit(fails == 0 ? 0 : 1);
    }
}
