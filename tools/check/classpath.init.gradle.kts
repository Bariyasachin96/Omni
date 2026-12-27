// Writes the app's REAL compile classpath -- what Gradle and AGP resolve, AARs
// already unpacked to their classes jars -- to the file named by -PevOut.
// tools/bootstrap.sh uses it for the minSdk check. It replaced tools/fetch-deps.py
// (2026-09-23), a hand-written resolver that walked every version it met rather
// than the ones Gradle selects, and so put jars on the classpath (transition,
// dynamicanimation, legacy-support) that the real build does not have.
// A CI JOB LOADS IT NOW (2026-12-27). .github/workflows/app-compile.yml runs :app:evClasspath with this file and
// tools/ci/app-classpath.sh stages the result into tools/.cache for the harness jobs, which have neither Gradle nor the
// SDK. That sentence used to read "Local only: CI never loads this file", which was true when tools/bootstrap.sh was
// the only caller; it is false the moment a workflow runs the task, so it changes in the same commit as the caller.
// tools/bootstrap.sh and tools/check/minsdk-api.sh load it locally for the same reason: the minSdk check and the
// harnesses need the app's real classpath, not a hand-written list of jars.
allprojects {
    if (path == ":app") {
        afterEvaluate {
            tasks.register("evClasspath") {
                val cfg = configurations.getByName("debugCompileClasspath")
                val files = cfg.incoming.artifactView {
                    attributes {
                        attribute(Attribute.of("artifactType", String::class.java), "android-classes-jar")
                    }
                }.files
                val out = file(project.property("evOut") as String)
                inputs.files(files)
                doLast { out.writeText(files.files.joinToString("\n") { it.absolutePath } + "\n") }
            }
        }
    }
}
