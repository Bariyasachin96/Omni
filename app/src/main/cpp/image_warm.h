// THE DETECTOR'S TABLES ARE READ IN WHILE NOTHING IS WAITING FOR THEM
// (owner, 2026-10-07: "logically ... performance bahut hi fast", and the same
// day: "Karnal level per ... sari chijen").
//
// CLD2's tables are about 6 MB of read-only data inside this library, mapped
// from the file on demand. After a cold start of the process -- a reboot, an
// update, memory pressure that dropped the file from the page cache -- the
// first detection page-faults them in from storage one page at a time, on the
// synthesis thread, while the screen reader waits for the first word.
//
// THREE KERNEL HINTS, ALL ON ONE WORKER THREAD OF OUR OWN, NONE ON THE SPEAKING
// PATH, NO CLOCK IN ANY DECISION (the one clock read measures the populate for
// the harness's counter; nothing waits on it):
//
//  1. At library load (JNI_OnLoad -- the system binding the engine, before any
//     text exists): madvise(MADV_WILLNEED) over this object's read-only
//     segments, in 128 KB pieces. For a file mapping that is the kernel's
//     readahead: it queues the reads and returns. The kernel reads at most one
//     readahead window per request (force_page_cache_ra caps it at
//     max(io_pages, ra_pages)), so one call over a whole segment read only its
//     first part; 128 KB is the smallest window a device configures.
//
//  2. Then MADV_POPULATE_READ (Linux 5.14+, value 22) over the same pieces: the
//     page TABLES are filled too, so the first detection does not even take a
//     minor fault per page. The kernel is asked ONCE, before the first populate,
//     whether it knows that advice at all (madvise(NULL, 0, 22): 0 = it does,
//     -1/EINVAL = it does not), so a 4.19 or 5.10 kernel is known to lack it
//     before any populate is attempted, instead of being guessed at from a
//     failure -- and the answer is recorded, so nobody has to guess afterwards.
//     Step 1 then stands exactly as before. Inside a range the two refusals mean
//     different things and are counted apart: EINVAL is the kernel not knowing
//     the advice (stop), while ENOMEM, EFAULT and EAGAIN are about THAT piece
//     (skip it; the next one may succeed). One span across the gap between two
//     segments answers ENOMEM for the hole, which is why the ranges stay per
//     segment.
//
//  3. At every utterance start (nativeRewarmTables, one mutex + notify on the
//     synthesis thread): the worker asks mincore() whether the tables are
//     still in the page cache, and reads back only the pieces the kernel has
//     dropped since (memory pressure while the phone sat idle). A resident
//     check is one syscall per segment.
//
// Nothing is detected, copied or pinned (the page cache stays reclaimable), and
// if any step is refused the library behaves exactly as before.
//
// WHAT IT DID, IN NUMBERS (owner, 2026-12-25: no logging anywhere):
// evwarmCounters() at the foot of this file answers every counter -- the probe's
// verdict, bytes advised and populated, pieces refused for EINVAL and for
// anything else, and per rewarm run how many pieces mincore() found evicted, how
// many were read back, and how long the populate took. tools/verify/warmtables
// dlsym()s it and prints it; the shipped library keeps it local (exports.map), so
// the ABI gains nothing.
// Proof: tools/verify/warmtables/run.sh.
#pragma once
#include <link.h>
#include <dlfcn.h>
#include <sys/mman.h>
#include <unistd.h>
#include <pthread.h>
#include <stdint.h>
#include <stddef.h>
#include <errno.h>
#include <time.h>
#include <atomic>
#include <vector>

#ifndef MADV_POPULATE_READ
#define MADV_POPULATE_READ 22
#endif

namespace evwarm {

// THE COUNTERS, AND NOTHING ELSE: no line is written anywhere (the app has no
// logging), so this struct is how anyone learns whether step 2 was refused and
// whether step 3 ever found anything. Filled by evwarmCounters() below.
struct Counters {
    uint64_t probe;               // 0 = not asked yet, 1 = the kernel knows advice 22, 2 = it answered EINVAL
    int64_t  probeErrno;          // errno from that one call
    uint64_t adviseBytes;         // MADV_WILLNEED accepted, at load
    uint64_t adviseFailed;        // MADV_WILLNEED refused
    uint64_t populateBytes;       // MADV_POPULATE_READ accepted
    uint64_t populateRefused;     // pieces answered EINVAL: the kernel does not know the advice
    uint64_t populateFailed;      // pieces answered anything else (ENOMEM, EFAULT, EAGAIN)
    int64_t  populateErrno;       // the last such errno
    uint64_t rewarmRequests;      // requestRewarm() calls
    uint64_t rewarmRuns;          // rewarmEvicted() runs the worker has finished
    uint64_t rewarmPiecesMissing; // 128 KB pieces mincore() found short of a page
    uint64_t rewarmPiecesRead;    // pieces handed back to readIn()
    uint64_t rewarmPopulateBytes; // of those, what the page tables took
    uint64_t rewarmPopulateNanos; // how long the populate of those pieces took
    uint64_t loadPopulateNanos;   // the same, for the load-time populate
};

static std::atomic<int>      g_probe{0};
static std::atomic<int64_t>  g_probeErrno{0};
static std::atomic<uint64_t> g_adviseBytes{0};
static std::atomic<uint64_t> g_adviseFailed{0};
static std::atomic<uint64_t> g_populateBytes{0};
static std::atomic<uint64_t> g_populateRefused{0};
static std::atomic<uint64_t> g_populateFailed{0};
static std::atomic<int64_t>  g_populateErrno{0};
static std::atomic<uint64_t> g_rewarmRequests{0};
static std::atomic<uint64_t> g_rewarmRuns{0};
static std::atomic<uint64_t> g_rewarmPiecesMissing{0};
static std::atomic<uint64_t> g_rewarmPiecesRead{0};
static std::atomic<uint64_t> g_rewarmPopulateBytes{0};
static std::atomic<uint64_t> g_rewarmPopulateNanos{0};
static std::atomic<uint64_t> g_loadPopulateNanos{0};

struct Segment { uintptr_t start, end; };
static const uintptr_t kPiece = 128 * 1024;
static std::vector<Segment> g_segments;      // written once by the worker before it serves requests
static pthread_mutex_t g_lock = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t g_wake = PTHREAD_COND_INITIALIZER;
static bool g_rewarmWanted = false;
static bool g_started = false;

struct Find { uintptr_t addr; std::vector<Segment>* out; };

static int collectIfOwner(struct dl_phdr_info* info, size_t, void* data) {
    Find* f = static_cast<Find*>(data);
    bool owner = false;
    for (int i = 0; i < info->dlpi_phnum; i++) {
        const ElfW(Phdr)& ph = info->dlpi_phdr[i];
        if (ph.p_type != PT_LOAD) continue;
        uintptr_t s = info->dlpi_addr + ph.p_vaddr;
        if (f->addr >= s && f->addr < s + ph.p_memsz) { owner = true; break; }
    }
    if (!owner) return 0;
    long pageSize = sysconf(_SC_PAGESIZE);
    if (pageSize <= 0) return 1;
    uintptr_t mask = static_cast<uintptr_t>(pageSize) - 1;
    for (int i = 0; i < info->dlpi_phnum; i++) {
        const ElfW(Phdr)& ph = info->dlpi_phdr[i];
        // The read-only segments: the code and the tables. A writable one is
        // copied on write and holds nothing the detector reads cold.
        if (ph.p_type != PT_LOAD || (ph.p_flags & PF_W) || ph.p_filesz == 0) continue;
        uintptr_t s = (info->dlpi_addr + ph.p_vaddr) & ~mask;
        uintptr_t e = (info->dlpi_addr + ph.p_vaddr + ph.p_filesz + mask) & ~mask;
        f->out->push_back({s, e});
    }
    return 1;   // found: stop the walk
}

// The read-only segments of the object containing `anyAddress`.
static std::vector<Segment> segmentsOf(const void* anyAddress) {
    std::vector<Segment> out;
    Find f{ reinterpret_cast<uintptr_t>(anyAddress), &out };
    dl_iterate_phdr(collectIfOwner, &f);
    return out;
}

// DOES THIS KERNEL KNOW ADVICE 22? One call answers it and touches no memory
// either way: a zero-length request over no address is accepted (0) when the
// advice is one the kernel knows and refused (-1, EINVAL) when the number means
// nothing to it. That is the man page's own test, and the one Chromium uses for
// this same advice. Asked once, cached in g_probe, and never asked again.
static bool populateReadSupported() {
    int known = g_probe.load(std::memory_order_acquire);
    if (known == 0) {
        errno = 0;
        const int r = madvise(reinterpret_cast<void*>(0), 0, MADV_POPULATE_READ);
        g_probeErrno.store(r == 0 ? 0 : static_cast<int64_t>(errno), std::memory_order_relaxed);
        g_probe.store(r == 0 ? 1 : 2, std::memory_order_release);
        known = g_probe.load(std::memory_order_acquire);
    }
    return known == 1;
}

// Reads [s, e) in: readahead for every piece first (the reads queue up in
// parallel), then the page tables filled where the kernel can. Answers what the
// two passes did, so the caller can put it in the counters.
struct ReadIn { size_t advised, populated; uint64_t nanos; };

static ReadIn readIn(uintptr_t s, uintptr_t e) {
    ReadIn out{0, 0, 0};
    for (uintptr_t a = s; a < e; a += kPiece) {
        uintptr_t n = (e - a < kPiece) ? e - a : kPiece;
        if (madvise(reinterpret_cast<void*>(a), n, MADV_WILLNEED) == 0) out.advised += n;
        else g_adviseFailed.fetch_add(1, std::memory_order_relaxed);
    }
    // STEP 2 IS NOT ATTEMPTED AT ALL on a kernel that does not know the advice.
    if (!populateReadSupported()) return out;
    struct timespec t0, t1;
    clock_gettime(CLOCK_MONOTONIC, &t0);
    for (uintptr_t a = s; a < e; a += kPiece) {
        uintptr_t n = (e - a < kPiece) ? e - a : kPiece;
        errno = 0;
        if (madvise(reinterpret_cast<void*>(a), n, MADV_POPULATE_READ) != 0) {
            // TWO REFUSALS, TWO MEANINGS. EINVAL: the kernel does not know this
            // advice, the rest of the range would answer the same, so step 1
            // stands and the loop ends. ENOMEM/EFAULT/EAGAIN: this piece, not the
            // kernel -- counted, skipped, and the next piece still tried.
            const int failed = errno;
            g_populateErrno.store(static_cast<int64_t>(failed), std::memory_order_relaxed);
            if (failed == EINVAL) { g_populateRefused.fetch_add(1, std::memory_order_relaxed); break; }
            g_populateFailed.fetch_add(1, std::memory_order_relaxed);
            continue;
        }
        out.populated += n;
    }
    clock_gettime(CLOCK_MONOTONIC, &t1);
    const int64_t d = static_cast<int64_t>(t1.tv_sec - t0.tv_sec) * 1000000000LL
                    + static_cast<int64_t>(t1.tv_nsec - t0.tv_nsec);
    out.nanos = d > 0 ? static_cast<uint64_t>(d) : 0;
    g_populateBytes.fetch_add(out.populated, std::memory_order_relaxed);
    return out;
}

// Advises every read-only segment of the object that contains `anyAddress`.
// Answers how many bytes were advised (0 if nothing was).
static size_t adviseOwnImage(const void* anyAddress) {
    size_t advised = 0;
    for (const Segment& g : segmentsOf(anyAddress)) advised += readIn(g.start, g.end).advised;
    return advised;
}

// Reads back the pieces the kernel dropped. Answers how many pieces it read.
static size_t rewarmEvicted() {
    long pageSize = sysconf(_SC_PAGESIZE);
    if (pageSize <= 0) return 0;
    size_t pieces = 0;
    std::vector<unsigned char> resident;
    for (const Segment& g : g_segments) {
        size_t pages = (g.end - g.start) / static_cast<size_t>(pageSize);
        resident.assign(pages, 0);
        if (mincore(reinterpret_cast<void*>(g.start), g.end - g.start, resident.data()) != 0) continue;
        size_t perPiece = kPiece / static_cast<size_t>(pageSize);
        if (perPiece == 0) perPiece = 1;
        for (size_t p = 0; p < pages; p += perPiece) {
            size_t last = (p + perPiece < pages) ? p + perPiece : pages;
            bool missing = false;
            for (size_t q = p; q < last; q++) if (!(resident[q] & 1)) { missing = true; break; }
            if (!missing) continue;
            g_rewarmPiecesMissing.fetch_add(1, std::memory_order_relaxed);
            uintptr_t a = g.start + p * static_cast<size_t>(pageSize);
            uintptr_t b = g.start + last * static_cast<size_t>(pageSize);
            const ReadIn in = readIn(a, b);
            g_rewarmPiecesRead.fetch_add(1, std::memory_order_relaxed);
            g_rewarmPopulateBytes.fetch_add(in.populated, std::memory_order_relaxed);
            g_rewarmPopulateNanos.fetch_add(in.nanos, std::memory_order_relaxed);
            pieces++;
        }
    }
    return pieces;
}

static void* worker(void* anyAddress) {
    std::vector<Segment> segs = segmentsOf(anyAddress);
    uint64_t loadNanos = 0;
    for (const Segment& g : segs) {
        const ReadIn in = readIn(g.start, g.end);
        g_adviseBytes.fetch_add(in.advised, std::memory_order_relaxed);
        loadNanos += in.nanos;
    }
    g_loadPopulateNanos.fetch_add(loadNanos, std::memory_order_relaxed);
    pthread_mutex_lock(&g_lock);
    g_segments = segs;
    for (;;) {
        while (!g_rewarmWanted) pthread_cond_wait(&g_wake, &g_lock);
        g_rewarmWanted = false;
        pthread_mutex_unlock(&g_lock);
        rewarmEvicted();
        g_rewarmRuns.fetch_add(1, std::memory_order_release);   // a run the harness can wait for
        pthread_mutex_lock(&g_lock);
    }
    return nullptr;
}

// Fire and forget, on a detached thread that then waits for rewarm requests.
static void startAdvisingOwnImage(const void* anyAddress) {
    pthread_mutex_lock(&g_lock);
    bool already = g_started;
    g_started = true;
    pthread_mutex_unlock(&g_lock);
    if (already) return;
    pthread_attr_t attr;
    if (pthread_attr_init(&attr) != 0) return;
    pthread_attr_setdetachstate(&attr, PTHREAD_CREATE_DETACHED);
    pthread_t t;
    pthread_create(&t, &attr, worker, const_cast<void*>(anyAddress));
    pthread_attr_destroy(&attr);
}

// An utterance is starting: have the worker check the tables are still in.
static void requestRewarm() {
    g_rewarmRequests.fetch_add(1, std::memory_order_relaxed);
    pthread_mutex_lock(&g_lock);
    g_rewarmWanted = true;
    pthread_cond_signal(&g_wake);
    pthread_mutex_unlock(&g_lock);
}

// THE COUNTERS, FOR THE HARNESS: tools/verify/warmtables dlsym()s this and
// prints every field (nothing is written to a log anywhere). Defined here
// because this header is included by one translation unit -- the JNI half, whose
// slicer (tools/verify/make_core_inc.py) drops the include. exports.map keeps it
// local in the shipped library; the harness links without that map, so the
// symbol is there for it.
extern "C" void evwarmCounters(Counters* out) {
    if (!out) return;
    out->probe = static_cast<uint64_t>(g_probe.load(std::memory_order_acquire));
    out->probeErrno = g_probeErrno.load(std::memory_order_relaxed);
    out->adviseBytes = g_adviseBytes.load(std::memory_order_relaxed);
    out->adviseFailed = g_adviseFailed.load(std::memory_order_relaxed);
    out->populateBytes = g_populateBytes.load(std::memory_order_relaxed);
    out->populateRefused = g_populateRefused.load(std::memory_order_relaxed);
    out->populateFailed = g_populateFailed.load(std::memory_order_relaxed);
    out->populateErrno = g_populateErrno.load(std::memory_order_relaxed);
    out->rewarmRequests = g_rewarmRequests.load(std::memory_order_relaxed);
    out->rewarmRuns = g_rewarmRuns.load(std::memory_order_acquire);
    out->rewarmPiecesMissing = g_rewarmPiecesMissing.load(std::memory_order_relaxed);
    out->rewarmPiecesRead = g_rewarmPiecesRead.load(std::memory_order_relaxed);
    out->rewarmPopulateBytes = g_rewarmPopulateBytes.load(std::memory_order_relaxed);
    out->rewarmPopulateNanos = g_rewarmPopulateNanos.load(std::memory_order_relaxed);
    out->loadPopulateNanos = g_loadPopulateNanos.load(std::memory_order_relaxed);
}

}  // namespace evwarm
