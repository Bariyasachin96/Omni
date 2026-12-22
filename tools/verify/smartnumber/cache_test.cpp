// THE CACHE'S CONTRACT, AND THE OLD CACHE FAILING IT.
//
// J-48: the smart-number keyword list was cached behind a single bool and never
// rebuilt, so a language enabled after the first number was read contributed no
// keywords until the process restarted.
//
// This harness runs the SAME assertions twice: once against LegacyCache, which is
// the old shape (a bool and a vector, copied out of tts_engine_core.cpp as it was
// before the fix), and once against the SmartNumberKeywordCache the app now uses.
// The legacy run must fail and the new one must pass - that is what makes this a
// test of the defect rather than of the fix alone.
//
// It compiles the header only: no CLD2, no JNI, no Android. The production wiring
// (which function builds the list) is not covered here and is not claimed to be;
// what is covered is the decision that was wrong.
#include <atomic>
#include <cstdio>
#include <string>
#include <thread>
#include <vector>

#include "smart_number_keywords.h"

namespace {

// The failures of the run in progress, and the real ones (a failure in the NEW
// cache, or the old one unexpectedly passing). The legacy run's failures are
// expected, so they are counted apart rather than failing the harness.
int runFailures = 0;
int realFailures = 0;

void check(bool ok, const std::string& what) {
    if (!ok) {
        runFailures++;
        std::printf("  FAIL  %s\n", what.c_str());
    } else {
        std::printf("  ok    %s\n", what.c_str());
    }
}

// The list the app builds: English keywords are always present (the "*" row),
// and a language's own keywords appear when its code is in the hints.
SmartNumberKeywordCache::List buildFor(const std::string& hints) {
    SmartNumberKeywordCache::List out{"mobile", "phone"};
    if (hints.find("gu") != std::string::npos) out.push_back("mobail");
    if (hints.find("hi") != std::string::npos) out.push_back("mobile-hindi");
    return out;
}

bool has(const SmartNumberKeywordCache::List& list, const std::string& word) {
    for (const auto& one : list) if (one == word) return true;
    return false;
}

// THE OLD SHAPE, copied from tts_engine_core.cpp before 2026-12-23: a bool that
// is set once and a vector that is written once.
class LegacyCache {
public:
    using Snapshot = SmartNumberKeywordCache::Snapshot;
    Snapshot get(const std::string& hints, const std::function<SmartNumberKeywordCache::List(const std::string&)>& build) {
        if (valid_) return snapshot_;
        snapshot_ = std::make_shared<const SmartNumberKeywordCache::List>(build(hints));
        valid_ = true;
        return snapshot_;
    }
    unsigned long builds() const { return valid_ ? 1 : 0; }
private:
    bool valid_ = false;
    Snapshot snapshot_;
};

// The assertions, run against either cache. `label` names the run.
template <typename Cache>
void run(const char* label) {
    std::printf("%s\n", label);
    runFailures = 0;
    Cache cache;
    auto english = cache.get("en", buildFor);
    check(english->size() == 2 && has(*english, "mobile"), "English hints give the always-on keywords");
    check(cache.builds() == 1, "the first call built once");

    auto again = cache.get("en", buildFor);
    check(again.get() == english.get(), "the same hints return the cached list, not a rebuild");
    check(cache.builds() == 1, "and the build count did not move");

    // THE DEFECT: a language is enabled after the first number was read.
    auto gujarati = cache.get("en,gu", buildFor);
    check(has(*gujarati, "mobail"), "Gujarati enabled later brings its own keywords");
    check(cache.builds() == 2, "and the list was rebuilt for the new hints");

    // The snapshot taken before the change is still whole: a rebuild must not
    // pull the list out from under a loop that is iterating it.
    check(english->size() == 2 && !has(*english, "mobail"), "the earlier snapshot is unchanged");

    auto hindi = cache.get("en,gu,hi", buildFor);
    check(has(*hindi, "mobail") && has(*hindi, "mobile-hindi"), "a third language follows too");
    check(cache.builds() == 3, "and the count follows the changes");

    auto back = cache.get("en", buildFor);
    check(back->size() == 2 && !has(*back, "mobail"), "turning a language off takes its keywords away again");
}

}  // namespace

int main() {
    // 1. The old shape must fail these assertions; if it passes, the harness is
    //    not testing the defect and says so.
    run<LegacyCache>("legacy cache (the shape before the fix) - expected to FAIL");
    const int legacyFailures = runFailures;
    runFailures = 0;
    check(legacyFailures > 0, "the old cache fails the contract, as it should");
    if (legacyFailures == 0) realFailures++;
    std::printf("  (the old shape failed %d of the contract's assertions, as expected)\n", legacyFailures);

    // 2. The shape the app uses now must pass all of them.
    run<SmartNumberKeywordCache>("keyed cache (the shape after the fix) - expected to pass");
    realFailures += runFailures;
    runFailures = 0;

    // 3. Concurrent readers with a changing hint list: no crash, no torn list.
    {
        SmartNumberKeywordCache shared;
        std::atomic<bool> stop{false};
        std::atomic<int> torn{0};
        std::thread writer([&] {
            for (int i = 0; i < 2000; i++) shared.get(i % 2 == 0 ? "en" : "en,gu", buildFor);
            stop = true;
        });
        std::vector<std::thread> readers;
        for (int t = 0; t < 4; t++) readers.emplace_back([&] {
            while (!stop) {
                auto snapshot = shared.get("en,gu", buildFor);
                // A list is either the English one or the Gujarati one, never a
                // half-written mix: "mobail" implies three entries here.
                if (has(*snapshot, "mobail") && snapshot->size() != 3) torn++;
            }
        });
        writer.join();
        for (auto& r : readers) r.join();
        check(torn == 0, "no reader ever saw a torn list");
        realFailures += runFailures;
        runFailures = 0;
    }

    std::printf("\n%s (%d unexpected failure%s)\n", realFailures == 0 ? "PASS" : "FAIL",
                realFailures, realFailures == 1 ? "" : "s");
    return realFailures == 0 ? 0 : 1;
}
