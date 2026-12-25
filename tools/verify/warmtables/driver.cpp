// See run.sh.
#include <dlfcn.h>
#include <link.h>
#include <fcntl.h>
#include <sys/mman.h>
#include <unistd.h>
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <thread>
#include <vector>
#include <sys/resource.h>

struct Seg { uintptr_t s, e; };
static std::vector<Seg> segs;
static const char* soPath;

// THE WORKER'S OWN NUMBERS (image_warm.h, evwarmCounters). Same fields, same
// order: the app logs nothing, so this is the only way to see whether the kernel
// was asked about advice 22, whether step 2 populated anything, and whether a
// rewarm found a single evicted piece.
struct Counters {
    uint64_t probe;
    int64_t  probeErrno;
    uint64_t adviseBytes;
    uint64_t adviseFailed;
    uint64_t populateBytes;
    uint64_t populateRefused;
    uint64_t populateFailed;
    int64_t  populateErrno;
    uint64_t rewarmRequests;
    uint64_t rewarmRuns;
    uint64_t rewarmPiecesMissing;
    uint64_t rewarmPiecesRead;
    uint64_t rewarmPopulateBytes;
    uint64_t rewarmPopulateNanos;
    uint64_t loadPopulateNanos;
};

static void counters(void* h, Counters* c) {
    typedef void (*Fn)(Counters*);
    Fn fn = (Fn)dlsym(h, "evwarmCounters");
    if (!fn) { fprintf(stderr, "no evwarmCounters\n"); exit(2); }
    memset(c, 0, sizeof *c);
    fn(c);
}
// The worker answers a request asynchronously; rewarmRuns is bumped after a run
// finishes, so waiting for it is waiting for the work, not for a timer.
static void waitRuns(void* h, uint64_t want, Counters* out) {
    for (int i = 0; i < 600; i++) {
        counters(h, out);
        if (out->rewarmRuns >= want) return;
        std::this_thread::sleep_for(std::chrono::milliseconds(5));
    }
}
static const char* probeName(uint64_t p) {
    return p == 1 ? "supported" : (p == 2 ? "refused" : "unasked");
}

static int collect(struct dl_phdr_info* info, size_t, void*) {
    if (!info->dlpi_name || !strstr(info->dlpi_name, "libeasyvoice.so")) return 0;
    long ps = sysconf(_SC_PAGESIZE); uintptr_t m = ps - 1;
    for (int i = 0; i < info->dlpi_phnum; i++) {
        const ElfW(Phdr)& ph = info->dlpi_phdr[i];
        if (ph.p_type != PT_LOAD || (ph.p_flags & PF_W) || ph.p_filesz == 0) continue;
        uintptr_t s = (info->dlpi_addr + ph.p_vaddr) & ~m;
        uintptr_t e = (info->dlpi_addr + ph.p_vaddr + ph.p_filesz + m) & ~m;
        segs.push_back({s, e});
    }
    return 1;
}
static long resident(long* total) {
    long ps = sysconf(_SC_PAGESIZE), r = 0; *total = 0;
    for (auto& g : segs) {
        size_t n = (g.e - g.s) / ps; std::vector<unsigned char> v(n);
        if (mincore((void*)g.s, g.e - g.s, v.data()) != 0) { perror("mincore"); exit(2); }
        for (auto c : v) r += (c & 1);
        *total += n;
    }
    return r;
}
static long minorFaults() { struct rusage u; getrusage(RUSAGE_SELF, &u); return u.ru_minflt; }
static long faultsInTouch = 0;
static double touchAll() {
    long ps = sysconf(_SC_PAGESIZE); volatile unsigned long sum = 0;
    long f0 = minorFaults();
    auto t0 = std::chrono::steady_clock::now();
    for (auto& g : segs) for (uintptr_t a = g.s; a < g.e; a += ps) sum += *(volatile const unsigned char*)a;
    double ms = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - t0).count();
    faultsInTouch = minorFaults() - f0;
    return ms;
}
static void evict() {
    int fd = open(soPath, O_RDONLY); if (fd < 0) { perror("open"); exit(2); }
    fdatasync(fd); posix_fadvise(fd, 0, 0, POSIX_FADV_DONTNEED); close(fd);
}

// One round per PROCESS: a library that dlclose cannot unload (libstdc++'s
// unique symbols make it NODELETE) would stay mapped and resident otherwise.
//   driver <lib> cold|advised   prints: mode before resident total ms
static long waitResident(long before, long* total) {
    long last = -1, now = before;
    for (int i = 0; i < 300 && now != last; i++) {
        last = now; std::this_thread::sleep_for(std::chrono::milliseconds(10)); now = resident(total);
    }
    return now;
}
// One round per PROCESS: a library that dlclose cannot unload (libstdc++'s
// unique symbols make it NODELETE) would stay mapped and resident otherwise.
//   driver <lib> cold|advised     prints: mode before resident total ms faults
//                                 and, once the load advice ran, the probe's
//                                 answer: probe <0 unasked|1 known|2 EINVAL> <errno>
//   driver <lib> rewarm           loads + advises, asks for a rewarm with every
//                                 page resident (nowarm: the counters must not
//                                 move), then evicts the tables the way memory
//                                 pressure does, asks again, and prints
//                                   rewarm <resident-after-evict> <after> <total>
//                                   warm <pieces-missing> <pieces-read> <bytes>
//                                        <nanos> <runs> <refused>
int main(int argc, char** argv) {
    soPath = argv[1];
    bool advised = strcmp(argv[2], "cold") != 0;
    long total = 0;
    evict();
    void* h = dlopen(soPath, RTLD_NOW | RTLD_LOCAL);
    if (!h) { fprintf(stderr, "dlopen: %s\n", dlerror()); return 2; }
    dl_iterate_phdr(collect, nullptr);
    if (segs.empty()) { fprintf(stderr, "no read-only segments found\n"); return 2; }
    long before = resident(&total);
    if (advised) {
        typedef int (*OnLoad)(void*, void*);
        OnLoad onLoad = (OnLoad)dlsym(h, "JNI_OnLoad");
        if (!onLoad) { fprintf(stderr, "no JNI_OnLoad\n"); return 2; }
        onLoad(nullptr, nullptr);
        // the harness waits for the reads to land (the app never does)
        waitResident(before, &total);
        Counters c;
        counters(h, &c);
        printf("probe %llu %lld %s\n", (unsigned long long)c.probe, (long long)c.probeErrno, probeName(c.probe));
        // WHAT THE POPULATE ITSELF RETURNED, PER PIECE (2026-12-25). The round's resident count is read by mincore
        // AFTER this returns, so a short round has three possible causes and the harness must be able to tell them
        // apart: the advice was refused (populateRefused), a piece failed for another errno (populateFailed), or
        // the kernel said yes and the pages were not resident by the time mincore looked (populateBytes moved and
        // the round is still short - eviction, or a container kernel answering success without doing the work).
        printf("populate %llu %llu %llu %lld\n", (unsigned long long)c.populateBytes,
               (unsigned long long)c.populateRefused, (unsigned long long)c.populateFailed, (long long)c.populateErrno);
    }
    if (strcmp(argv[2], "rewarm") == 0) {
        typedef void (*Rewarm)(void*, void*);
        Rewarm rw = (Rewarm)dlsym(h, "Java_com_sachinbaria_easyvoice_EasyVoiceTtsService_nativeRewarmTables");
        if (!rw) { fprintf(stderr, "no nativeRewarmTables\n"); return 2; }
        Counters c0, c1, c2, c3;
        counters(h, &c0);
        // (a) A REQUEST WITH NOTHING EVICTED. waitResident() above stopped changing,
        // so every page is in: the counters must not move. This is the half that
        // says the counter reports evictions rather than requests.
        rw(nullptr, nullptr);
        waitRuns(h, c0.rewarmRuns + 1, &c1);
        long residentNow = resident(&total);
        printf("nowarm %llu %llu %llu %ld %ld\n",
               (unsigned long long)(c1.rewarmPiecesMissing - c0.rewarmPiecesMissing),
               (unsigned long long)(c1.rewarmPiecesRead - c0.rewarmPiecesRead),
               (unsigned long long)(c1.rewarmRuns - c0.rewarmRuns),
               residentNow, total);
        // (b) Evict: unmap our pages (MADV_PAGEOUT, what reclaim does) and drop the
        // file's pages from the cache. Then one request: the counters must move.
        for (auto& g : segs) madvise((void*)g.s, g.e - g.s, 21 /* MADV_PAGEOUT */);
        evict();
        long evicted = resident(&total);
        counters(h, &c2);
        rw(nullptr, nullptr);
        waitRuns(h, c2.rewarmRuns + 1, &c3);
        long back = waitResident(evicted, &total);
        printf("rewarm %ld %ld %ld\n", evicted, back, total);
        printf("warm %llu %llu %llu %llu %llu %llu\n",
               (unsigned long long)(c3.rewarmPiecesMissing - c2.rewarmPiecesMissing),
               (unsigned long long)(c3.rewarmPiecesRead - c2.rewarmPiecesRead),
               (unsigned long long)(c3.rewarmPopulateBytes - c2.rewarmPopulateBytes),
               (unsigned long long)(c3.rewarmPopulateNanos - c2.rewarmPopulateNanos),
               (unsigned long long)(c3.rewarmRuns - c2.rewarmRuns),
               (unsigned long long)(c3.populateRefused - c2.populateRefused));
        return 0;
    }
    long res = resident(&total);
    double ms = touchAll();
    printf("%s %ld %ld %ld %.3f %ld\n", advised ? "advised" : "cold", before, res, total, ms, faultsInTouch);
    return 0;
}
