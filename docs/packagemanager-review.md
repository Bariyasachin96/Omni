# The PackageManager surface: every call, checked

Owner, 2026-12-23: "Go through the PackageManager surface properly - all of it, not
only the overloads: no gaps, everything working correctly." This is that review, as
a list, including the calls that are fine, so "checked" means checked.

Read on `instinct/integration` at `7802f359`, against AOSP's
`PackageManager.java` (`refs/heads/main`) for the API questions.

**The one finding, first.** `queryIntentActivities(Intent, int)` and
`getApplicationInfo(String, int)` are **not** deprecated: neither carries
`@Deprecated`, and the flags form's javadoc says what it is for - "use
`queryIntentActivities(Intent, ResolveInfoFlags)` when long flags are needed". Flags
0 is not a long flag. `PerAppScreens` had branched to the flags forms above API 33
and suppressed `DEPRECATION` below it on the belief that the int form was
deprecated; both suppressions suppressed nothing, and the same call with no
suppression already compiled in the module (`EngineFinder.isInstalled`). The branch
and its two helpers are deleted (patch 59), and the deprecated-API gate now covers 14
suppressions rather than 16.

## Every call

| # | call | where | what it is for | empty answer | throw path | guard |
|---|---|---|---|---|---|---|
| 1 | `queryIntentServices(intent, MATCH_ALL)` | `EngineFinder.kt:157` (`queryEngines`) | discover every installed TTS service - the app's own widest query | empty list = "no engines", and the framework's list is consulted (`:1298`); **distinct from a failure**, which returns `null` | caught, logged with the stack, `answered=false` -> `null` = "could not ask" | `MATCH_ALL` is API 23, minSdk 24: none needed |
| 2 | `queryIntentServices(intent, MATCH_DEFAULT_ONLY)` | `EngineFinder.kt:240` (`frameworkVisible`) | the framework's own question, the flag AOSP's `TtsEngines` uses | an empty set marks every listed engine `WHY_SYSTEM` - so it must not be returned for a failure | caught -> `null`, and **nothing is marked** from an unanswerable question | API 1: none |
| 3 | `queryIntentActivities(intent, 0)` | `PerAppScreens.kt:139` (`readLauncherApps`) | the launcher app list for the per-app screens | empty list -> empty app list, which the screen already renders | caught -> `emptyList()` | none needed (patch 59 removed the branch that thought otherwise) |
| 4 | `getApplicationInfo(pkg, 0)` | `EngineFinder.kt:1016` (`isInstalled`), `PerAppScreens.kt:156` | is the package installed / its label | `NameNotFoundException` is the "no" answer | caught -> `false` / the package name | none |
| 5 | `getApplicationLabel(info)` | `PerAppScreens.kt:156` | the name to show | n/a (info came from #4) | inside the same `try` | none |
| 6 | `resolveActivity(intent, 0)` | `ConfigurationScreen.kt:241` (`voiceDataIntent`) | does the engine have an `ACTION_INSTALL_TTS_DATA` activity | `null` -> no button, which is the intended state | caught -> `null` | none |
| 7 | `Intent.resolveActivity(pm)` | `AboutActivity.kt:211` | is there any app that takes the UPI link | `null` -> the "no UPI app" toast | caught -> `null` | the manifest's `<queries>` names the scheme, so package visibility is right |
| 8 | `resolveService(intent, 0)` | `EasyVoiceTtsService.kt:3060` | the engine's TTS service component, to bind the keep-alive | `null` or no `serviceInfo` -> logged, nothing bound | caught | none |
| 9 | `checkSignatures(self, pkg)` | `EngineFinder.kt:607` (`isSelfEngine`) | is this package signed with our key | `SIGNATURE_UNKNOWN_PACKAGE` is a *value*, not an exception -> "not us" | caught -> `false` | none; the same call A1 proposes against `com.google.android.gms` |
| 10 | `loadLabel(pm)` (through `ResolveInfo`) | `EngineFinder.kt:85` (`engineLabel`), `PerAppScreens.kt:140` | an engine's or an app's own label | a label that will not load is caught and the package name is used | caught | none |

Also checked and found correct: `PackageManager.PERMISSION_GRANTED` comparisons
(`Announcements.kt:164`, `EasyVoiceTtsService.kt:7206`) - a constant, no call; and
`ApplicationInfo.FLAG_SYSTEM`/`FLAG_UPDATED_SYSTEM_APP` (`EngineFinder.kt:164`),
which decide "system image" and are read from the `ResolveInfo` the query already
returned rather than asked again.

## What the review looked for, and what it found

- **Versioned overloads**: one belief was wrong (above); every other call is a form
  that exists at minSdk 24, and the flags forms that remain are used with 0 flags
  where the platform needs them for a long-flag future, not as a deprecation dodge.
- **Empty answers**: every call distinguishes "nothing there" from "could not ask" -
  #1 and #2 both, and #2's distinction is load-bearing because an empty set marks
  engines while an unanswerable question must mark none.
- **Throw paths**: every call is inside a `try`; the two that matter (#1, #2) log and
  return a null that the caller treats as "unknown", never as "none".
- **Gaps**: nothing the app needs is missing from the surface it uses - package
  visibility is declared in the manifest for the one implicit query that needs it
  (#7), and no call reads a package list the app is not entitled to.

## Not measurable from here

Whether a real phone drops a *disabled* TTS engine from the `MATCH_ALL` query (#1),
and whether the framework's `MATCH_DEFAULT_ONLY` answer (#2) behaves as modelled on a
phone with a stripped engine. Both are on the phone list with A1's signer question;
the harnesses model them and the entries say so.
