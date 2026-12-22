// THE SMART-NUMBER KEYWORD LIST, CACHED ON THE HINT LIST IT WAS BUILT FROM.
//
// WHAT WENT WRONG (J-48, found 2026-12-23). The list of keywords that make a
// number "phone shaped" is derived from the enabled-language hints, and it was
// cached behind a single `bool valid` flag: built once, never rebuilt, with a
// comment asserting "the answer never changes once built". The answer does
// change - setLanguageHints exists to change it - so a language enabled after
// the first number had been read contributed no keywords until the process
// restarted, and a phone number in that language was grouped as ordinary digits.
//
// WHY A KEYED CACHE RATHER THAN A CLEARED FLAG. Clearing the flag from
// setLanguageHints would fix today's path and leave the next one to remember the
// same call. Keying the cache on the hint string it was built from makes the
// cache correct by construction: any caller that sees a different list gets a
// rebuilt one, whether or not somebody remembered to invalidate.
//
// WHY A SHARED SNAPSHOT RATHER THAN A REFERENCE. The old code returned a
// reference to a vector that was written once; with a rebuild in the picture a
// reference could be replaced under a caller that is iterating it. Each caller
// holds a shared_ptr to an immutable list instead, so a rebuild can never pull
// the list out from under a running loop - the same shape the file already uses
// for its language sets (IMMUTABLE shared snapshots, owner 2026-10-01).
#ifndef EASYVOICE_SMART_NUMBER_KEYWORDS_H
#define EASYVOICE_SMART_NUMBER_KEYWORDS_H

#include <functional>
#include <memory>
#include <mutex>
#include <string>
#include <utility>
#include <vector>

class SmartNumberKeywordCache {
public:
    using List = std::vector<std::string>;
    using Snapshot = std::shared_ptr<const List>;

    // The list for `hints`: the cached one when it was built from exactly this
    // hint string, a freshly built one otherwise. `build` runs OUTSIDE the lock
    // (it reads the hint state under its own mutex, and taking one lock inside
    // the other is how a deadlock is written).
    Snapshot get(const std::string& hints, const std::function<List(const std::string&)>& build) {
        {
            std::lock_guard<std::mutex> lock(mutex_);
            if (current_ && builtFrom_ == hints) return current_;
        }
        List built = build(hints);
        std::lock_guard<std::mutex> lock(mutex_);
        // Another thread may have stored this same list while we were building;
        // either answer is correct, and keeping the stored one avoids a second
        // rebuild on every thread that raced here.
        if (!current_ || builtFrom_ != hints) {
            current_ = std::make_shared<const List>(std::move(built));
            builtFrom_ = hints;
            builds_++;
        }
        return current_;
    }

    // How many lists have been built. For the harness only: it is what turns
    // "the cache followed the hints" from a claim into a count.
    unsigned long builds() const {
        std::lock_guard<std::mutex> lock(mutex_);
        return builds_;
    }

private:
    mutable std::mutex mutex_;
    Snapshot current_;
    std::string builtFrom_;
    unsigned long builds_ = 0;
};

#endif  // EASYVOICE_SMART_NUMBER_KEYWORDS_H
