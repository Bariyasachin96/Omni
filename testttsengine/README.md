# testttsengine: the test-only stub TTS engine

**Not part of Easy Voice. It is never built into the app, never published, and its
classes are checked out of every artifact the build produces.**

## What it is for

The owner's report (2026-12-23) is that Google's engine stops binding after an
update, and that the system's installed engines do not bind properly. Two of the
failure shapes behind that cannot be produced with the engines an emulator image
happens to carry:

* an engine that **answers its init with SUCCESS and then reports no voices**
  (J-22). Every real engine on the image reports voices, so an app that waits for a
  voice that never arrives cannot be caught there;
* an engine whose **init never answers at all** (J-21). The framework's own bind
  succeeds and the callback never comes, so the client sits on a silence it cannot
  tell apart from a slow engine.

This module is an engine the harness can put into exactly those states. It is one
service, one mode file, and no behaviour of its own.

## How the harness drives it

One word in the app's private `files/mode` chooses the behaviour, written before
each scenario with `run-as`:

| mode | what the engine does | which scenario uses it |
| --- | --- | --- |
| `empty` (default) | binds, init succeeds, **no voices**, refuses every language | the app must not wait for a voice that will never come (J-22) |
| `normal` | one English voice | a control: the app must be able to read this engine at all |
| `slow` | holds the binder back for two minutes in `onBind` | the app's 30 s restore watchdog, both branches (J-21) |

```sh
adb install -r testttsengine-debug.apk
adb shell run-as com.sachinbaria.easyvoice.testonly.stubengine \
    sh -c 'echo slow > files/mode'
```

`tools/ci/engine-scenarios.sh` uses it for the scenarios an emulator image cannot
provide; it says there which scenario reads which mode.

## What keeps it out of the product

Checked, not promised:

* **its own application, its own applicationId** (`com.sachinbaria.easyvoice.testonly.stubengine`),
  and nothing in `:app` or `:sender` depends on this module, so it cannot be inside
  either APK or the Play bundle;
* **no release variant at all**: `build.gradle.kts` disables it, so there is no
  signed release artifact of a test module to publish, and the release path never
  builds this module;
* **`tools/check/apk-packaging.sh` proves it is in no artifact**: on every build it
  reads each published APK's and the bundle's dex and fails if a class of this
  package is in one. If it cannot read an artifact's dex, it fails as unproven
  rather than passing quietly. That check runs on the publish path too, so a build
  that carried this module could not reach a release.

## What it does not prove

It is a model, not Google. It can be silent, empty or slow on demand; it cannot
refuse a language it used to speak the way Google's engine does on the owner's
phone. A green run of the scenarios that use it proves the app's half of the
failure -- that it handles an engine with no voices, an engine that never answers,
and an engine that disappears mid-restore -- and says nothing about Google's own
code.
