plugins {
    base
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.android.kotlin.multiplatform.library) apply false
    alias(libs.plugins.android.builtin.kotlin) apply false
    alias(libs.plugins.kotlin.multiplatform) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.jetbrains.compose) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.sqldelight) apply false
    alias(libs.plugins.google.services) apply false
    alias(libs.plugins.roborazzi) apply false
}

configurations.configureEach {
    resolutionStrategy.cacheChangingModulesFor(0, "seconds")
}

// CMP-10674 (iOS crash on a re-entrant FlushCoroutineDispatcher.flush() while typing): every
// configuration of every project that resolves the Compose UI iOS platform klibs at the patch base
// version gets the patched build instead (third_party/compose-ui-1.13.0/README.md). Kotlin
// Multiplatform reaches these modules through the root `org.jetbrains.compose.ui:ui` module's
// `available-at` redirect; that redirect is an ordinary dependency edge in Gradle's graph, so this
// rule rewrites it like a direct dependency. The root `ui` module and everything else stay on the
// official release. The versions and klib SHA-256s live in gradle.properties
// (raft.composeUiPatch.*); scripts/ci/check_compose_ui_patch_pin.py fails CI once composePlugin
// moves off the base. `:verifyComposeUiPatch` (below) proves the rule took effect.
val raftComposeUiPatchReadme = "third_party/compose-ui-1.13.0/README.md"
val raftComposeUiPatchBase = providers.gradleProperty("raft.composeUiPatch.base").orNull
val raftComposeUiPatchVersion = providers.gradleProperty("raft.composeUiPatch.version").orNull
val raftComposeUiPatchOn = raftComposeUiPatchBase != null && raftComposeUiPatchVersion != null
// Kotlin/Native target name -> the Compose UI platform module (patched klib) it links.
val raftComposeUiPatchModules = mapOf(
    "ios_arm64" to "ui-iosarm64",
    "ios_simulator_arm64" to "ui-iossimulatorarm64",
)
if (raftComposeUiPatchOn) {
    val patchedModules = raftComposeUiPatchModules.values.toSet()
    allprojects {
        configurations.configureEach {
            resolutionStrategy.eachDependency {
                if (requested.group == "org.jetbrains.compose.ui" &&
                    requested.name in patchedModules &&
                    requested.version == raftComposeUiPatchBase
                ) {
                    useVersion(raftComposeUiPatchVersion!!)
                    because("CMP-10674 fix, see $raftComposeUiPatchReadme")
                }
            }
        }
    }
}

// Fails the build unless every iOS klib configuration and iOS link task resolves the patched
// Compose UI klibs, byte for byte. Per Kotlin Multiplatform project with iOS targets, a
// `verifyComposeUiPatch` task resolves, for each iOS target:
// - every compilation's klib configuration (`<target>CompileKlibraries` for main,
//   `<target>TestCompileKlibraries` for test): org.jetbrains.compose.ui:ui-ios* may resolve only
//   at raft.composeUiPatch.version, the target's module must be there whenever the root `ui` is
//   (always in :shared), and its klib must match raft.composeUiPatch.sha256.<module>;
// - the libraries and export libraries of every binary's link task (the cocoapods `pod`
//   framework: linkPod{Debug,Release}FrameworkIos*): the klib files the linker gets must be the
//   patched ones (file name and SHA-256), and in :shared the target's klib must be among them.
// Every iOS link task depends on it, so no framework links without the check. With the pin
// properties absent it only logs "pin off". CI also runs `:verifyComposeUiPatch` explicitly in
// test.yml (iOS compile), ios-release.yml and ios-simulator-app.yml.
tasks.register("verifyComposeUiPatch") {
    group = "verification"
    description = "Checks that iOS builds resolve the CMP-10674 patched Compose UI klibs ($raftComposeUiPatchReadme)."
    val pinOn = raftComposeUiPatchOn
    doLast {
        if (!pinOn) logger.lifecycle("verifyComposeUiPatch: pin off (no raft.composeUiPatch.* in gradle.properties)")
    }
}
if (raftComposeUiPatchOn) {
    val patchedVersion = raftComposeUiPatchVersion!!
    val readme = raftComposeUiPatchReadme
    val targetModules = raftComposeUiPatchModules
    val expectedSha256 = targetModules.values.associateWith { module ->
        val key = "raft.composeUiPatch.sha256.$module"
        val value = providers.gradleProperty(key).orNull?.trim()?.lowercase()
        require(value != null && Regex("[0-9a-f]{64}").matches(value)) {
            "gradle.properties: $key must be the 64-hex SHA-256 of $module-$patchedVersion.klib ($readme)"
        }
        value
    }
    fun sha256(file: File): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
    allprojects {
        val projectPath = path
        // :shared links the app framework, so every iOS configuration / link task there must
        // carry the patched klib; elsewhere only projects that resolve the root `ui` must.
        val anchor = projectPath == ":shared"
        plugins.withId("org.jetbrains.kotlin.multiplatform") {
            val task = tasks.register("verifyComposeUiPatch") {
                group = "verification"
                description = "Checks this project's iOS klibs are the CMP-10674 patched Compose UI ($readme)."
                // (label, module this target must link, configuration)
                val configs = mutableListOf<Triple<String, String, Configuration>>()
                // (label, module this target must link, klib files the link task passes on)
                val links = mutableListOf<Triple<String, String, FileCollection>>()
                val kotlin = project.extensions.getByType(
                    org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension::class.java
                )
                kotlin.targets.withType(org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget::class.java)
                    .forEach { target ->
                        val module = targetModules[target.konanTarget.name] ?: return@forEach
                        target.compilations.forEach { compilation ->
                            val name = compilation.compileDependencyConfigurationName
                            configs += Triple("$projectPath:$name", module, project.configurations.getByName(name))
                        }
                        target.binaries.forEach { binary ->
                            val link = binary.linkTaskProvider.get()
                            val linked = project.files(link.libraries, link.exportLibraries)
                            // Run after whatever produces those files (e.g. downloadKotlinNativeDistribution,
                            // other projects' klibs); reading them earlier is an error in Gradle 9.
                            dependsOn(linked)
                            links += Triple("$projectPath:${link.name}", module, linked)
                        }
                    }
                doLast {
                    val errors = mutableListOf<String>()
                    var checked = 0
                    fun checkKlib(label: String, module: String, file: File) {
                        val actual = sha256(file)
                        if (actual != expectedSha256.getValue(module)) {
                            errors += "$label: $module klib ${file.name} has SHA-256 $actual, expected " +
                                "${expectedSha256.getValue(module)} (raft.composeUiPatch.sha256.$module). The artifact " +
                                "repository served different bytes than the published patched build."
                        }
                    }
                    configs.forEach { (label, module, configuration) ->
                        checked++
                        val components = configuration.incoming.resolutionResult.allComponents
                            .mapNotNull { it.id as? org.gradle.api.artifacts.component.ModuleComponentIdentifier }
                            .filter { it.group == "org.jetbrains.compose.ui" }
                        val hasRootUi = components.any { it.module == "ui" }
                        val platform = components.filter { it.module in targetModules.values }
                        platform.filter { it.version != patchedVersion }.forEach {
                            errors += "$label resolved ${it.displayName}, not $patchedVersion: the CMP-10674 pin did not apply."
                        }
                        if ((anchor || hasRootUi) && platform.none { it.module == module }) {
                            errors += "$label has no org.jetbrains.compose.ui:$module at all" +
                                (if (hasRootUi) " although it resolves the root ui module" else "") + "."
                        }
                        // Only the two platform modules' klibs: nothing else is downloaded, and
                        // project artifacts (task outputs not built yet) are never touched.
                        configuration.incoming.artifactView {
                            componentFilter {
                                it is org.gradle.api.artifacts.component.ModuleComponentIdentifier &&
                                    it.group == "org.jetbrains.compose.ui" && it.module in targetModules.values
                            }
                        }.artifacts.artifacts.forEach { artifact ->
                            val id = artifact.id.componentIdentifier as org.gradle.api.artifacts.component.ModuleComponentIdentifier
                            if (id.version == patchedVersion) checkKlib(label, id.module, artifact.file)
                        }
                    }
                    // A link task only sees files. Gradle's module cache keeps a klib at
                    // .../<group>/<module>/<version>/<hash>/<file>; the file is named after the
                    // .module's file name (ui-iosArm64Main-<version>.klib), not the URL.
                    val looksLikeUiKlib = Regex("""ui-ios(arm64|simulatorarm64)(main)?-.*""")
                    links.forEach { (label, module, files) ->
                        checked++
                        var found = false
                        files.files.forEach { file ->
                            val versionDir: File? = file.parentFile?.parentFile
                            val moduleDir: File? = versionDir?.parentFile
                            val cachedModule: String? = moduleDir?.name
                                ?.takeIf { moduleDir?.parentFile?.name == "org.jetbrains.compose.ui" }
                                ?.takeIf { it in targetModules.values }
                            if (cachedModule != null) {
                                val version = versionDir?.name
                                if (version != patchedVersion) {
                                    errors += "$label links org.jetbrains.compose.ui:$cachedModule:$version " +
                                        "(${file.name}), not $patchedVersion: the CMP-10674 pin did not apply."
                                } else if (!file.isFile) {
                                    errors += "$label links ${file.path}, which is not a klib file."
                                } else {
                                    checkKlib(label, cachedModule, file)
                                    if (cachedModule == module) found = true
                                }
                            } else if (looksLikeUiKlib.matches(file.name.lowercase())) {
                                errors += "$label links ${file.path}, a Compose UI iOS klib outside Gradle's " +
                                    "module cache layout; cannot tell its version."
                            }
                        }
                        if (anchor && !found) {
                            errors += "$label does not link org.jetbrains.compose.ui:$module:$patchedVersion."
                        }
                    }
                    if (errors.isNotEmpty()) {
                        throw GradleException(
                            "CMP-10674 Compose UI patch check failed ($readme):\n" +
                                errors.joinToString("\n") { "  - $it" }
                        )
                    }
                    logger.lifecycle("verifyComposeUiPatch $projectPath: $checked iOS configurations/link tasks use $patchedVersion")
                }
            }
            rootProject.tasks.named("verifyComposeUiPatch") { dependsOn(task) }
            // Every iOS link (Xcode's nested syncFramework included) runs the check first.
            project.extensions.getByType(org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension::class.java)
                .targets.withType(org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget::class.java)
                .configureEach {
                    if (konanTarget.name in targetModules) {
                        binaries.configureEach { linkTaskProvider.configure { dependsOn(task) } }
                    }
                }
        }
    }
}

// CMP-11242 (iOS 1.41.0 SIGABRT on late setMarkedText on inactive BasicTextFieldInputDelegate):
// every configuration of every project that resolves the Compose Foundation iOS platform klibs at
// the patch base version gets the patched build instead
// (third_party/compose-foundation-ios-1.13.0/README.md). Kotlin Multiplatform reaches these
// modules through the root `org.jetbrains.compose.foundation:foundation` module's `available-at`
// redirect; that redirect is an ordinary dependency edge in Gradle's graph, so this rule rewrites
// it like a direct dependency. The root `foundation` module, `foundation-layout`, Android/desktop
// targets and everything else stay on the official release (or the separate Android foundation
// patch). The versions and klib SHA-256s live in gradle.properties
// (raft.composeFoundationIosPatch.*); scripts/ci/check_compose_foundation_ios_patch_pin.py fails
// CI once composePlugin moves off the base. `:verifyComposeFoundationIosPatch` (below) proves the
// rule took effect.
val raftComposeFoundationIosPatchReadme = "third_party/compose-foundation-ios-1.13.0/README.md"
val raftComposeFoundationIosPatchBase = providers.gradleProperty("raft.composeFoundationIosPatch.base").orNull
val raftComposeFoundationIosPatchVersion = providers.gradleProperty("raft.composeFoundationIosPatch.version").orNull
val raftComposeFoundationIosPatchOn =
    raftComposeFoundationIosPatchBase != null && raftComposeFoundationIosPatchVersion != null
// Kotlin/Native target name -> the Compose Foundation platform module (patched klib) it links.
val raftComposeFoundationIosPatchModules = mapOf(
    "ios_arm64" to "foundation-iosarm64",
    "ios_simulator_arm64" to "foundation-iossimulatorarm64",
)
if (raftComposeFoundationIosPatchOn) {
    val patchedModules = raftComposeFoundationIosPatchModules.values.toSet()
    allprojects {
        configurations.configureEach {
            resolutionStrategy.eachDependency {
                if (requested.group == "org.jetbrains.compose.foundation" &&
                    requested.name in patchedModules &&
                    requested.version == raftComposeFoundationIosPatchBase
                ) {
                    useVersion(raftComposeFoundationIosPatchVersion!!)
                    because("CMP-11242 fix, see $raftComposeFoundationIosPatchReadme")
                }
            }
        }
    }
}

// Fails the build unless every iOS klib configuration and iOS link task resolves the patched
// Compose Foundation klibs, byte for byte. Per Kotlin Multiplatform project with iOS targets, a
// `verifyComposeFoundationIosPatch` task resolves, for each iOS target:
// - every compilation's klib configuration (`<target>CompileKlibraries` for main,
//   `<target>TestCompileKlibraries` for test):
//   org.jetbrains.compose.foundation:foundation-ios* may resolve only at
//   raft.composeFoundationIosPatch.version, the target's module must be there whenever the root
//   `foundation` is (always in :shared), and its klib must match
//   raft.composeFoundationIosPatch.sha256.<module>;
// - the libraries and export libraries of every binary's link task (the cocoapods `pod`
//   framework: linkPod{Debug,Release}FrameworkIos*): the klib files the linker gets must be the
//   patched ones (file name and SHA-256), and in :shared the target's klib must be among them.
// Every iOS link task depends on it, so no framework links without the check. With the pin
// properties absent it only logs "pin off". CI also runs `:verifyComposeFoundationIosPatch`
// explicitly in test.yml (iOS compile), ios-release.yml and ios-simulator-app.yml.
tasks.register("verifyComposeFoundationIosPatch") {
    group = "verification"
    description = "Checks that iOS builds resolve the CMP-11242 patched Compose Foundation klibs ($raftComposeFoundationIosPatchReadme)."
    val pinOn = raftComposeFoundationIosPatchOn
    doLast {
        if (!pinOn) {
            logger.lifecycle(
                "verifyComposeFoundationIosPatch: pin off (no raft.composeFoundationIosPatch.* in gradle.properties)"
            )
        }
    }
}
if (raftComposeFoundationIosPatchOn) {
    val patchedVersion = raftComposeFoundationIosPatchVersion!!
    val readme = raftComposeFoundationIosPatchReadme
    val targetModules = raftComposeFoundationIosPatchModules
    val expectedSha256 = targetModules.values.associateWith { module ->
        val key = "raft.composeFoundationIosPatch.sha256.$module"
        val value = providers.gradleProperty(key).orNull?.trim()?.lowercase()
        require(value != null && Regex("[0-9a-f]{64}").matches(value)) {
            "gradle.properties: $key must be the 64-hex SHA-256 of $module-$patchedVersion.klib ($readme)"
        }
        value
    }
    fun sha256(file: File): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
    allprojects {
        val projectPath = path
        // :shared links the app framework, so every iOS configuration / link task there must
        // carry the patched klib; elsewhere only projects that resolve the root `foundation` must.
        val anchor = projectPath == ":shared"
        plugins.withId("org.jetbrains.kotlin.multiplatform") {
            val task = tasks.register("verifyComposeFoundationIosPatch") {
                group = "verification"
                description = "Checks this project's iOS klibs are the CMP-11242 patched Compose Foundation ($readme)."
                // (label, module this target must link, configuration)
                val configs = mutableListOf<Triple<String, String, Configuration>>()
                // (label, module this target must link, klib files the link task passes on)
                val links = mutableListOf<Triple<String, String, FileCollection>>()
                val kotlin = project.extensions.getByType(
                    org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension::class.java
                )
                kotlin.targets.withType(org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget::class.java)
                    .forEach { target ->
                        val module = targetModules[target.konanTarget.name] ?: return@forEach
                        target.compilations.forEach { compilation ->
                            val name = compilation.compileDependencyConfigurationName
                            configs += Triple("$projectPath:$name", module, project.configurations.getByName(name))
                        }
                        target.binaries.forEach { binary ->
                            val link = binary.linkTaskProvider.get()
                            val linked = project.files(link.libraries, link.exportLibraries)
                            // Run after whatever produces those files (e.g. downloadKotlinNativeDistribution,
                            // other projects' klibs); reading them earlier is an error in Gradle 9.
                            dependsOn(linked)
                            links += Triple("$projectPath:${link.name}", module, linked)
                        }
                    }
                doLast {
                    val errors = mutableListOf<String>()
                    var checked = 0
                    fun checkKlib(label: String, module: String, file: File) {
                        val actual = sha256(file)
                        if (actual != expectedSha256.getValue(module)) {
                            errors += "$label: $module klib ${file.name} has SHA-256 $actual, expected " +
                                "${expectedSha256.getValue(module)} (raft.composeFoundationIosPatch.sha256.$module). " +
                                "The artifact repository served different bytes than the published patched build."
                        }
                    }
                    configs.forEach { (label, module, configuration) ->
                        checked++
                        val components = configuration.incoming.resolutionResult.allComponents
                            .mapNotNull { it.id as? org.gradle.api.artifacts.component.ModuleComponentIdentifier }
                            .filter { it.group == "org.jetbrains.compose.foundation" }
                        val hasRootFoundation = components.any { it.module == "foundation" }
                        val platform = components.filter { it.module in targetModules.values }
                        platform.filter { it.version != patchedVersion }.forEach {
                            errors += "$label resolved ${it.displayName}, not $patchedVersion: the CMP-11242 pin did not apply."
                        }
                        if ((anchor || hasRootFoundation) && platform.none { it.module == module }) {
                            errors += "$label has no org.jetbrains.compose.foundation:$module at all" +
                                (if (hasRootFoundation) " although it resolves the root foundation module" else "") + "."
                        }
                        // Only the two platform modules' klibs: nothing else is downloaded, and
                        // project artifacts (task outputs not built yet) are never touched.
                        configuration.incoming.artifactView {
                            componentFilter {
                                it is org.gradle.api.artifacts.component.ModuleComponentIdentifier &&
                                    it.group == "org.jetbrains.compose.foundation" && it.module in targetModules.values
                            }
                        }.artifacts.artifacts.forEach { artifact ->
                            val id = artifact.id.componentIdentifier as org.gradle.api.artifacts.component.ModuleComponentIdentifier
                            if (id.version == patchedVersion) checkKlib(label, id.module, artifact.file)
                        }
                    }
                    // A link task only sees files. Gradle's module cache keeps a klib at
                    // .../<group>/<module>/<version>/<hash>/<file>; the file is named after the
                    // .module's file name (foundation-iosArm64Main-<version>.klib), not the URL.
                    val looksLikeFoundationKlib = Regex("""foundation-ios(arm64|simulatorarm64)(main)?-.*""")
                    links.forEach { (label, module, files) ->
                        checked++
                        var found = false
                        files.files.forEach { file ->
                            val versionDir: File? = file.parentFile?.parentFile
                            val moduleDir: File? = versionDir?.parentFile
                            val cachedModule: String? = moduleDir?.name
                                ?.takeIf { moduleDir?.parentFile?.name == "org.jetbrains.compose.foundation" }
                                ?.takeIf { it in targetModules.values }
                            if (cachedModule != null) {
                                val version = versionDir?.name
                                if (version != patchedVersion) {
                                    errors += "$label links org.jetbrains.compose.foundation:$cachedModule:$version " +
                                        "(${file.name}), not $patchedVersion: the CMP-11242 pin did not apply."
                                } else if (!file.isFile) {
                                    errors += "$label links ${file.path}, which is not a klib file."
                                } else {
                                    checkKlib(label, cachedModule, file)
                                    if (cachedModule == module) found = true
                                }
                            } else if (looksLikeFoundationKlib.matches(file.name.lowercase())) {
                                errors += "$label links ${file.path}, a Compose Foundation iOS klib outside Gradle's " +
                                    "module cache layout; cannot tell its version."
                            }
                        }
                        if (anchor && !found) {
                            errors += "$label does not link org.jetbrains.compose.foundation:$module:$patchedVersion."
                        }
                    }
                    if (errors.isNotEmpty()) {
                        throw GradleException(
                            "CMP-11242 Compose Foundation iOS patch check failed ($readme):\n" +
                                errors.joinToString("\n") { "  - $it" }
                        )
                    }
                    logger.lifecycle(
                        "verifyComposeFoundationIosPatch $projectPath: $checked iOS configurations/link tasks use $patchedVersion"
                    )
                }
            }
            rootProject.tasks.named("verifyComposeFoundationIosPatch") { dependsOn(task) }
            // Every iOS link (Xcode's nested syncFramework included) runs the check first.
            project.extensions.getByType(org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension::class.java)
                .targets.withType(org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget::class.java)
                .configureEach {
                    if (konanTarget.name in targetModules) {
                        binaries.configureEach { linkTaskProvider.configure { dependsOn(task) } }
                    }
                }
        }
    }
}

// iOS SIGABRT in SkTypeface_Mac::onCharsToGlyphs while laying out a formula (Hands 4048b989,
// f67238e4, 09e9da2a): latex-renderer's Apple glyph measuring called Skiko's
// Font.measureTextWidth(String), which on Kotlin/Native reads a UTF-8 buffer as UTF-16. Every
// configuration of every project that resolves the latex-renderer iOS platform klibs at the patch
// base version gets the patched build instead (third_party/latex-renderer-1.9.0/README.md). Kotlin
// Multiplatform reaches them through the root latex-renderer module's `available-at` redirect,
// which this rule rewrites like a direct dependency. The root module, latex-parser and every other
// target stay on the official release. Versions and klib SHA-256s: raft.latexRendererPatch.* in
// gradle.properties. The build fails once hrmLatex moves off the base (drop or rebuild the patch).
val raftLatexPatchReadme = "third_party/latex-renderer-1.9.0/README.md"
val raftLatexPatchBase = providers.gradleProperty("raft.latexRendererPatch.base").orNull
val raftLatexPatchVersion = providers.gradleProperty("raft.latexRendererPatch.version").orNull
val raftLatexPatchOn = raftLatexPatchBase != null && raftLatexPatchVersion != null
val raftLatexPatchGroup = "io.github.huarangmeng"
// Kotlin/Native target name -> the latex-renderer platform module (patched klib) it links.
val raftLatexPatchModules = mapOf(
    "ios_arm64" to "latex-renderer-iosarm64",
    "ios_simulator_arm64" to "latex-renderer-iossimulatorarm64",
)
if (raftLatexPatchOn) {
    val catalogVersion = libs.versions.hrmLatex.get()
    if (catalogVersion != raftLatexPatchBase) {
        throw GradleException(
            "gradle/libs.versions.toml hrmLatex is $catalogVersion but raft.latexRendererPatch.base is " +
                "$raftLatexPatchBase: the patched iOS klibs would no longer apply. Rebuild the patch for " +
                "$catalogVersion or delete the raft.latexRendererPatch.* lines ($raftLatexPatchReadme)."
        )
    }
    require(Regex("""\Q$raftLatexPatchBase\E-raft\.[1-9][0-9]*""").matches(raftLatexPatchVersion!!)) {
        "raft.latexRendererPatch.version must be $raftLatexPatchBase-raft.<N> ($raftLatexPatchReadme)"
    }
    val patchedModules = raftLatexPatchModules.values.toSet()
    allprojects {
        configurations.configureEach {
            resolutionStrategy.eachDependency {
                if (requested.group == raftLatexPatchGroup &&
                    requested.name in patchedModules &&
                    requested.version == raftLatexPatchBase
                ) {
                    useVersion(raftLatexPatchVersion!!)
                    because("iOS glyph-width SIGABRT fix, see $raftLatexPatchReadme")
                }
            }
        }
    }
}

// Fails the build unless the iOS klib configurations and link tasks that carry latex-renderer get
// the patched klibs, byte for byte: per Kotlin Multiplatform project with iOS targets, every
// compilation's klib configuration may resolve latex-renderer-ios* only at
// raft.latexRendererPatch.version (and in :shared must resolve the target's module), each such klib
// must match raft.latexRendererPatch.sha256.<module>, and every link task's libraries must be the
// patched files. Every iOS link task depends on it, and `:verifyComposeUiPatch` (which test.yml,
// ios-release.yml and ios-simulator-app.yml run before compiling iOS) depends on the root task.
val raftLatexPatchVerify = tasks.register("verifyLatexRendererPatch") {
    group = "verification"
    description = "Checks that iOS builds resolve the patched latex-renderer klibs ($raftLatexPatchReadme)."
    val pinOn = raftLatexPatchOn
    doLast {
        if (!pinOn) logger.lifecycle("verifyLatexRendererPatch: pin off (no raft.latexRendererPatch.* in gradle.properties)")
    }
}
tasks.named("verifyComposeUiPatch") { dependsOn(raftLatexPatchVerify) }
if (raftLatexPatchOn) {
    val patchedVersion = raftLatexPatchVersion!!
    val readme = raftLatexPatchReadme
    val latexGroup = raftLatexPatchGroup
    val targetModules = raftLatexPatchModules
    val expectedSha256 = targetModules.values.associateWith { module ->
        val key = "raft.latexRendererPatch.sha256.$module"
        val value = providers.gradleProperty(key).orNull?.trim()?.lowercase()
        require(value != null && Regex("[0-9a-f]{64}").matches(value)) {
            "gradle.properties: $key must be the 64-hex SHA-256 of $module-$patchedVersion.klib ($readme)"
        }
        value
    }
    fun sha256(file: File): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
    allprojects {
        val projectPath = path
        // :shared is the only project that depends on latex-renderer; it must always carry it.
        val anchor = projectPath == ":shared"
        plugins.withId("org.jetbrains.kotlin.multiplatform") {
            val task = tasks.register("verifyLatexRendererPatch") {
                group = "verification"
                description = "Checks this project's iOS klibs carry the patched latex-renderer ($readme)."
                val configs = mutableListOf<Triple<String, String, Configuration>>()
                val links = mutableListOf<Triple<String, String, FileCollection>>()
                val kotlin = project.extensions.getByType(
                    org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension::class.java
                )
                kotlin.targets.withType(org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget::class.java)
                    .forEach { target ->
                        val module = targetModules[target.konanTarget.name] ?: return@forEach
                        target.compilations.forEach { compilation ->
                            val name = compilation.compileDependencyConfigurationName
                            configs += Triple("$projectPath:$name", module, project.configurations.getByName(name))
                        }
                        target.binaries.forEach { binary ->
                            val link = binary.linkTaskProvider.get()
                            val linked = project.files(link.libraries, link.exportLibraries)
                            dependsOn(linked)
                            links += Triple("$projectPath:${link.name}", module, linked)
                        }
                    }
                doLast {
                    val errors = mutableListOf<String>()
                    var checked = 0
                    fun checkKlib(label: String, module: String, file: File) {
                        val actual = sha256(file)
                        if (actual != expectedSha256.getValue(module)) {
                            errors += "$label: $module klib ${file.name} has SHA-256 $actual, expected " +
                                "${expectedSha256.getValue(module)} (raft.latexRendererPatch.sha256.$module)."
                        }
                    }
                    configs.forEach { (label, module, configuration) ->
                        checked++
                        val platform = configuration.incoming.resolutionResult.allComponents
                            .mapNotNull { it.id as? org.gradle.api.artifacts.component.ModuleComponentIdentifier }
                            .filter { it.group == latexGroup && it.module in targetModules.values }
                        platform.filter { it.version != patchedVersion }.forEach {
                            errors += "$label resolved ${it.displayName}, not $patchedVersion: the latex-renderer pin did not apply."
                        }
                        if (anchor && platform.none { it.module == module }) {
                            errors += "$label has no $latexGroup:$module at all."
                        }
                        configuration.incoming.artifactView {
                            componentFilter {
                                it is org.gradle.api.artifacts.component.ModuleComponentIdentifier &&
                                    it.group == latexGroup && it.module in targetModules.values
                            }
                        }.artifacts.artifacts.forEach { artifact ->
                            val id = artifact.id.componentIdentifier as org.gradle.api.artifacts.component.ModuleComponentIdentifier
                            if (id.version == patchedVersion && artifact.file.name.endsWith(".klib")) {
                                checkKlib(label, id.module, artifact.file)
                            }
                        }
                    }
                    // Link tasks see files: Gradle's module cache keeps a klib at
                    // .../<group>/<module>/<version>/<hash>/<file>.
                    links.forEach { (label, module, files) ->
                        checked++
                        var found = false
                        files.files.forEach { file ->
                            val versionDir: File? = file.parentFile?.parentFile
                            val moduleDir: File? = versionDir?.parentFile
                            val cachedModule: String? = moduleDir?.name
                                ?.takeIf { moduleDir?.parentFile?.name == latexGroup }
                                ?.takeIf { it in targetModules.values }
                            if (cachedModule != null && file.name.endsWith(".klib")) {
                                if (versionDir?.name != patchedVersion) {
                                    errors += "$label links $latexGroup:$cachedModule:${versionDir?.name} (${file.name}), " +
                                        "not $patchedVersion: the latex-renderer pin did not apply."
                                } else {
                                    checkKlib(label, cachedModule, file)
                                    if (cachedModule == module) found = true
                                }
                            }
                        }
                        if (anchor && !found) errors += "$label does not link $latexGroup:$module:$patchedVersion."
                    }
                    if (errors.isNotEmpty()) {
                        throw GradleException(
                            "latex-renderer patch check failed ($readme):\n" + errors.joinToString("\n") { "  - $it" }
                        )
                    }
                    logger.lifecycle("verifyLatexRendererPatch $projectPath: $checked iOS configurations/link tasks use $patchedVersion")
                }
            }
            rootProject.tasks.named("verifyLatexRendererPatch") { dependsOn(task) }
            project.extensions.getByType(org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension::class.java)
                .targets.withType(org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget::class.java)
                .configureEach {
                    if (konanTarget.name in targetModules) {
                        binaries.configureEach { linkTaskProvider.configure { dependsOn(task) } }
                    }
                }
        }
    }
}

// Detached-node crash on Android ("Cannot read CompositionLocal because the Modifier node is not
// currently attached"): every configuration of every project that resolves
// androidx.compose.foundation:foundation-android at the patch base version gets the patched AAR
// instead (third_party/compose-foundation-1.13.1/README.md). Compose Multiplatform reaches it through
// the root androidx.compose.foundation:foundation module's `available-at` redirect, and the androidx
// Compose BOM constrains it; like a direct dependency, both are edges this rule rewrites. iOS and
// desktop use the JetBrains foundation and never request this module. The versions and the AAR's
// SHA-256 live in gradle.properties (raft.composeFoundationPatch.*).
// `:verifyComposeFoundationPatch` (below) proves the rule took effect and fails the build once
// foundation-android resolves to anything else, as it does after a Compose Multiplatform upgrade.
val raftComposeFoundationPatchReadme = "third_party/compose-foundation-1.13.1/README.md"
val raftComposeFoundationPatchBase = providers.gradleProperty("raft.composeFoundationPatch.base").orNull
val raftComposeFoundationPatchVersion = providers.gradleProperty("raft.composeFoundationPatch.version").orNull
val raftComposeFoundationPatchOn = raftComposeFoundationPatchBase != null && raftComposeFoundationPatchVersion != null
val raftComposeFoundationPatchGroup = "androidx.compose.foundation"
val raftComposeFoundationPatchModule = "foundation-android"
if (raftComposeFoundationPatchOn) {
    allprojects {
        configurations.configureEach {
            resolutionStrategy.eachDependency {
                if (requested.group == raftComposeFoundationPatchGroup &&
                    requested.name == raftComposeFoundationPatchModule &&
                    requested.version == raftComposeFoundationPatchBase
                ) {
                    useVersion(raftComposeFoundationPatchVersion!!)
                    because("detached-node crash fix, see $raftComposeFoundationPatchReadme")
                }
            }
        }
    }
}

// Fails the build unless the Android runtime classpaths resolve the patched foundation AAR, byte for
// byte. In :androidApp (each build type's runtime classpath: it holds every module's dependencies,
// so it is what the APK and bundle contain; the connected tests' and the debug unit tests') and
// :shared (debug, release, and its debug unit and connected tests', the Robolectric suite among them),
// a `verifyComposeFoundationPatch` task resolves those classpaths and fails when:
// - androidx.compose.foundation:foundation-android resolves at any version but
//   raft.composeFoundationPatch.version: the patch is built from raft.composeFoundationPatch.base
//   only, so a Compose upgrade has left it behind (re-make it for the new version, or remove the pin);
// - debugRuntimeClasspath, releaseRuntimeClasspath or debugUnitTestRuntimeClasspath is missing or
//   has no foundation-android at all;
// - the AAR is not raft.composeFoundationPatch.sha256.foundation-android.
// Every Android build of those projects runs it first (`preBuild` depends on it), so no APK, bundle
// or unit test runs without the check. With the pin properties absent it only logs "pin off". CI
// also runs `:verifyComposeFoundationPatch` explicitly in test.yml (Android gate),
// android-release.yml and android-alpha.yml.
tasks.register("verifyComposeFoundationPatch") {
    group = "verification"
    description = "Checks that Android builds resolve the patched Compose foundation AAR ($raftComposeFoundationPatchReadme)."
    val pinOn = raftComposeFoundationPatchOn
    doLast {
        if (!pinOn) logger.lifecycle("verifyComposeFoundationPatch: pin off (no raft.composeFoundationPatch.* in gradle.properties)")
    }
}
if (raftComposeFoundationPatchOn) {
    val patchedVersion = raftComposeFoundationPatchVersion!!
    val baseVersion = raftComposeFoundationPatchBase!!
    val readme = raftComposeFoundationPatchReadme
    val foundationGroup = raftComposeFoundationPatchGroup
    val foundationModule = raftComposeFoundationPatchModule
    val shaKey = "raft.composeFoundationPatch.sha256.$foundationModule"
    val expectedSha256: String =
        providers.gradleProperty(shaKey).orNull?.trim()?.lowercase()
            ?.takeIf { Regex("[0-9a-f]{64}").matches(it) }
            ?: throw GradleException(
                "gradle.properties: $shaKey must be the 64-hex SHA-256 of $foundationModule-$patchedVersion.aar ($readme)"
            )
    // The Android runtime classpaths each project checks: every build type's (what the APKs and
    // bundles contain), the connected tests', and the debug unit tests' (CI's Robolectric suite).
    val androidClasspaths = mapOf(
        ":androidApp" to Regex("(?!.*UnitTest).+RuntimeClasspath|debugUnitTestRuntimeClasspath"),
        ":shared" to Regex("(debug|release)RuntimeClasspath|debug(UnitTest|AndroidTest)RuntimeClasspath"),
    )
    // Present in both projects; they must hold foundation-android (the app builds, the unit tests).
    val requiredClasspaths = listOf("debugRuntimeClasspath", "releaseRuntimeClasspath", "debugUnitTestRuntimeClasspath")
    fun aarSha256(file: File): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
    allprojects {
        val projectPath = path
        val classpathPattern = androidClasspaths[projectPath] ?: return@allprojects
        val task = tasks.register("verifyComposeFoundationPatch") {
            group = "verification"
            description = "Checks this project's Android classpaths use the patched Compose foundation AAR ($readme)."
            // Listed when the task runs: the Android plugin adds the variants' configurations after
            // the build scripts are evaluated, and a script may realize this task before that.
            val projectConfigurations = project.configurations
            doLast {
                val errors = mutableListOf<String>()
                val classpaths = projectConfigurations.filter { it.isCanBeResolved && classpathPattern.matches(it.name) }
                requiredClasspaths.filter { name -> classpaths.none { it.name == name } }.forEach { name ->
                    errors += "$projectPath:$name not found among ${classpaths.map { it.name }}: the Android " +
                        "plugin's configuration names changed; update this check."
                }
                classpaths.forEach { configuration ->
                    val label = "$projectPath:${configuration.name}"
                    val resolved = configuration.incoming.resolutionResult.allComponents
                        .mapNotNull { it.id as? org.gradle.api.artifacts.component.ModuleComponentIdentifier }
                        .filter { it.group == foundationGroup && it.module == foundationModule }
                    resolved.filter { it.version != patchedVersion }.forEach {
                        val why =
                            if (it.version == baseVersion) {
                                "The pin did not apply: a request or constraint for $baseVersion was not rewritten."
                            } else {
                                "The patch is built from $foundationModule $baseVersion only, so a Compose upgrade " +
                                    "left it behind: re-make it for ${it.version} (a new third_party entry and -raft.N " +
                                    "build) or remove the pin (raft.composeFoundationPatch.* and its wiring, 'When to " +
                                    "remove' in $readme)."
                            }
                        errors += "$label resolved ${it.displayName}, not $patchedVersion. $why"
                    }
                    if (configuration.name in requiredClasspaths && resolved.isEmpty()) {
                        errors += "$label has no $foundationGroup:$foundationModule at all."
                    }
                    // Only foundation-android's own files: nothing else is downloaded, and project
                    // artifacts (task outputs not built yet) are never touched.
                    var aars = 0
                    configuration.incoming.artifactView {
                        componentFilter {
                            it is org.gradle.api.artifacts.component.ModuleComponentIdentifier &&
                                it.group == foundationGroup && it.module == foundationModule
                        }
                    }.artifacts.artifacts.forEach { artifact ->
                        val id = artifact.id.componentIdentifier as org.gradle.api.artifacts.component.ModuleComponentIdentifier
                        if (id.version == patchedVersion && artifact.file.name.endsWith(".aar")) {
                            aars++
                            val actual = aarSha256(artifact.file)
                            if (actual != expectedSha256) {
                                errors += "$label: ${artifact.file.name} ($foundationModule $patchedVersion) has SHA-256 " +
                                    "$actual, expected $expectedSha256 ($shaKey). The artifact repository served " +
                                    "different bytes than the published patched build."
                            }
                        }
                    }
                    if (resolved.any { it.version == patchedVersion } && aars == 0) {
                        errors += "$label resolved $foundationModule $patchedVersion but no .aar file for it."
                    }
                }
                if (errors.isNotEmpty()) {
                    throw GradleException(
                        "Compose foundation patch check failed ($readme):\n" + errors.joinToString("\n") { "  - $it" }
                    )
                }
                logger.lifecycle(
                    "verifyComposeFoundationPatch $projectPath: ${classpaths.size} Android runtime classpaths use " +
                        "$foundationModule $patchedVersion (AAR SHA-256 $expectedSha256)"
                )
            }
        }
        rootProject.tasks.named("verifyComposeFoundationPatch") { dependsOn(task) }
        // Every Android build of this project (assemble, bundle, unit tests) runs the check first.
        tasks.configureEach { if (name == "preBuild") dependsOn(task) }
    }
}

// Task #32: per-test hang watchdog for JVM unit tests. A hung test must fail
// loud and named (HANG DETECTED + thread dump + fork exit 73) instead of
// burning the job timeout in silence. Config via Gradle JVM -D properties:
// raft.test.watchdog.{timeout.ms,heartbeat.ms,enabled}.
allprojects {
    tasks.withType(org.gradle.api.tasks.testing.Test::class.java).configureEach {
        addTestListener(build.raft.ci.HangWatchdogTestListener())
        // Robolectric downloads its android-all jars when a test first needs them, from
        // repo1.maven.org by default. Maven Central answers busy CI runners with HTTP 429
        // (2026-11-22: about 480 Robolectric classes failed per Android CI run with "Failed to
        // fetch maven artifact org.robolectric:android-all-instrumented"), so fetch them from
        // Google's mirror of Maven Central, which serves the same paths.
        systemProperty("robolectric.dependency.repo.id", "google-maven-central")
        systemProperty("robolectric.dependency.repo.url", "https://maven-central.storage-download.googleapis.com/maven2")
    }
}

// The :shared and :androidApp host unit tests (Robolectric) are the longest step of the Android
// CI job. Spread their test classes over up to 3 JVMs: 3 on the 4-vCPU GitHub runner, fewer on
// smaller machines. Override with -Praft.unitTest.maxParallelForks=N (1 = old serial run).
val raftUnitTestForks =
    providers.gradleProperty("raft.unitTest.maxParallelForks").map(String::toInt)
        .getOrElse((Runtime.getRuntime().availableProcessors() - 1).coerceIn(1, 3))
listOf(":shared", ":androidApp").forEach { path ->
    project(path) {
        tasks.withType(org.gradle.api.tasks.testing.Test::class.java)
            .matching { it.name.endsWith("UnitTest") }
            .configureEach { maxParallelForks = raftUnitTestForks }
    }
}

// Ordinary PR tier (artin 2026-11-22: "PRs run only a little, like slock"). On ordinary pull requests
// test.yml passes -Praft.unitTest.skipRobolectric=true (planner android_unit_scope=jvm): the unit-test
// tasks of :shared and :androidApp then skip every test class JUnit runs on Robolectric, every :shared
// screenshot test among them, and run the plain JVM classes. When test.yml also passes
// -Praft.unitTest.allowSelectedRobolectric=true alongside -Praft.unitTest.allowedRobolectricClassesFile=<path>
// (or -Praft.unitTest.includeClassesFile=<path>), explicitly selected non-screenshot Robolectric classes
// (up to the prioritized PR cap, in both selection_mode=selected and selection_mode=full) are exempted
// from skipRobolectric while all unselected Robolectric classes and all screenshot golden classes stay
// excluded. The classes come from the test sources, so a new Robolectric test needs nothing extra: a
// top-level class whose @RunWith names RobolectricTestRunner, ParameterizedRobolectricTestRunner or
// AndroidJUnit4 (Robolectric off a device), or that extends a class or runner of these sources that does
// (@RunWith is inherited). Comments and string literals do not count. The full tier (main and release-*
// pushes, nightly, full-ci, scope=full, the merge queue, record_screenshots) and local runs never set the
// property; without it nothing below runs. The other modules' host tests have no Robolectric on the classpath.
val raftSkipRobolectric =
    providers.gradleProperty("raft.unitTest.skipRobolectric")
        .map { it.equals("true", ignoreCase = true) }
        .getOrElse(false)

val raftAllowSelectedRobolectric =
    providers.gradleProperty("raft.unitTest.allowSelectedRobolectric")
        .map { it.equals("true", ignoreCase = true) }
        .getOrElse(false)

val raftSkipScreenshots =
    providers.gradleProperty("raft.unitTest.skipScreenshots")
        .map { it.equals("true", ignoreCase = true) }
        .getOrElse(false)

val raftSkipSharedScreenshots =
    providers.gradleProperty("raft.unitTest.skipSharedScreenshots")
        .map { it.equals("true", ignoreCase = true) }
        .getOrElse(false)

val raftOnlyScreenshots =
    providers.gradleProperty("raft.unitTest.onlyScreenshots")
        .map { it.equals("true", ignoreCase = true) }
        .getOrElse(false)

val raftScreenshotShardIndex =
    providers.gradleProperty("raft.unitTest.screenshotShardIndex")
        .map(String::toInt)
        .getOrElse(0)

val raftScreenshotShardCount =
    providers.gradleProperty("raft.unitTest.screenshotShardCount")
        .map(String::toInt)
        .getOrElse(1)

val raftUnitTestIncludeClassesFile =
    providers.gradleProperty("raft.unitTest.includeClassesFile")
        .orNull
        ?.trim()
        ?.takeIf { it.isNotEmpty() }

val raftUnitTestAllowedRobolectricClassesFile =
    providers.gradleProperty("raft.unitTest.allowedRobolectricClassesFile")
        .orNull
        ?.trim()
        ?.takeIf { it.isNotEmpty() }

fun raftRequestedRoborazziTask(): String? =
    gradle.startParameter.taskNames.firstOrNull { name ->
        val simple = name.substringAfterLast(':')
        simple.startsWith("verifyRoborazzi") ||
            simple.startsWith("recordRoborazzi") ||
            simple.startsWith("compareRoborazzi")
    }

fun raftRequestedSharedRoborazziTask(): String? =
    gradle.startParameter.taskNames.firstOrNull { name ->
        val simple = name.substringAfterLast(':')
        val isRoborazzi =
            simple.startsWith("verifyRoborazzi") ||
                simple.startsWith("recordRoborazzi") ||
                simple.startsWith("compareRoborazzi")
        isRoborazzi && (!name.contains(':') || name.startsWith(":shared:") || name.startsWith("shared:"))
    }

// [source] without comments (Kotlin block comments nest) and with string, char and backtick literals
// emptied; line breaks outside literals stay, so line-anchored patterns still see every line start.
fun raftCodeOnly(source: String): String {
    val out = StringBuilder(source.length)
    var i = 0
    while (i < source.length) {
        val c = source[i]
        if (source.startsWith("//", i)) {
            while (i < source.length && source[i] != '\n') i++
        } else if (source.startsWith("/*", i)) {
            var depth = 0
            while (i < source.length) {
                if (source.startsWith("/*", i)) {
                    depth++
                    i += 2
                } else if (source.startsWith("*/", i)) {
                    depth--
                    i += 2
                    if (depth == 0) break
                } else {
                    if (source[i] == '\n') out.append('\n')
                    i++
                }
            }
        } else if (source.startsWith("\"\"\"", i)) {
            val end = source.indexOf("\"\"\"", i + 3)
            i = if (end < 0) source.length else end + 3
            out.append("\"\"")
        } else if (c == '"' || c == '\'' || c == '`') {
            var j = i + 1
            while (j < source.length && source[j] != c && source[j] != '\n') j += if (source[j] == '\\') 2 else 1
            i = if (j < source.length && source[j] == c) j + 1 else j
            out.append(c).append(c)
        } else {
            out.append(c)
            i++
        }
    }
    return out.toString()
}

// Fully qualified names of the classes under [roots] that JUnit runs on Robolectric (see above).
fun raftRobolectricTestClasses(roots: List<File>): Set<String> {
    class Declared(val fqcn: String, val name: String, val runWith: String?, val supertypes: Set<String>)
    // Annotations at the start of a line, and a declaration's modifiers.
    val annotations = """(?:@[\w.]+(?:\([^)\n]*\))?[ \t]+)*"""
    val modifiers =
        """(?:(?:public|internal|private|protected|open|abstract|final|sealed|data|enum|annotation|value|inner|expect|actual)[ \t]+)*"""
    val runWithPattern = Regex("""^$annotations@(?:org\.junit\.runner\.)?RunWith\s*\(([^)]*)\)""", RegexOption.MULTILINE)
    val declarationPattern = Regex("""^$annotations$modifiers(?:class|interface|object)[ \t]+(\w+)""", RegexOption.MULTILINE)
    val packagePattern = Regex("""^\s*package\s+([\w.]+)""", RegexOption.MULTILINE)
    val parensPattern = Regex("""\((?:[^()]|\([^()]*\))*\)""")
    val wordPattern = Regex("""\w+""")
    val declared = mutableListOf<Declared>()
    roots.filter { it.isDirectory }
        .flatMap { root -> root.walkTopDown().filter { it.isFile && (it.extension == "kt" || it.extension == "java") }.toList() }
        .forEach { source ->
            val code = raftCodeOnly(source.readText())
            val pkg = packagePattern.find(code)?.groupValues?.get(1)
            val runWiths = runWithPattern.findAll(code).toList()
            val classes = declarationPattern.findAll(code).toList()
            // A top-level class's annotations lie between the previous top-level declaration and it.
            var regionStart = 0
            classes.forEachIndexed { index, match ->
                val name = match.groupValues[1]
                val headerStart = match.range.last + 1
                val next = classes.getOrNull(index + 1)?.range?.first ?: code.length
                val brace = code.indexOf('{', headerStart)
                val headerEnd = if (brace < 0 || brace > next) next else brace
                // Its supertypes are among the header's words once the parameter lists are gone.
                val header = code.substring(headerStart, headerEnd).replace(parensPattern, " ")
                declared += Declared(
                    fqcn = if (pkg == null) name else "$pkg.$name",
                    name = name,
                    runWith = runWiths.lastOrNull { it.range.first in regionStart..match.range.first }?.groupValues?.get(1),
                    supertypes = wordPattern.findAll(header).map { it.value }.toSet(),
                )
                regionStart = headerStart
            }
        }
    val robolectric = mutableSetOf("RobolectricTestRunner", "ParameterizedRobolectricTestRunner", "AndroidJUnit4")
    val skipped = sortedSetOf<String>()
    do {
        val before = skipped.size
        declared.filter { it.fqcn !in skipped }.forEach { declaration ->
            val runner = declaration.runWith?.let { arg -> wordPattern.findAll(arg).any { it.value in robolectric } } == true
            if (runner || declaration.supertypes.any { it in robolectric }) {
                skipped += declaration.fqcn
                robolectric += declaration.name
            }
        }
    } while (skipped.size != before)
    return skipped
}

// Fully qualified names of screenshot golden test classes under [roots]: subclasses of VCaseDesktopTest,
// classes with @RunWith(VCaseRunner), classes whose body calls RaftRobolectricScreenshot / captureRoboImage,
// or classes named *ScreenshotTest (plus subclasses of any of those).
fun raftScreenshotTestClasses(roots: List<File>): Set<String> {
    class Declared(
        val fqcn: String,
        val name: String,
        val runWith: String?,
        val supertypes: Set<String>,
        val body: String,
    )
    val annotations = """(?:@[\w.]+(?:\([^)\n]*\))?[ \t]+)*"""
    val modifiers =
        """(?:(?:public|internal|private|protected|open|abstract|final|sealed|data|enum|annotation|value|inner|expect|actual)[ \t]+)*"""
    val runWithPattern = Regex("""^$annotations@(?:org\.junit\.runner\.)?RunWith\s*\(([^)]*)\)""", RegexOption.MULTILINE)
    val declarationPattern = Regex("""^$annotations$modifiers(?:class|interface|object)[ \t]+(\w+)""", RegexOption.MULTILINE)
    val packagePattern = Regex("""^\s*package\s+([\w.]+)""", RegexOption.MULTILINE)
    val parensPattern = Regex("""\((?:[^()]|\([^()]*\))*\)""")
    val wordPattern = Regex("""\w+""")
    val declared = mutableListOf<Declared>()
    roots.filter { it.isDirectory }
        .flatMap { root -> root.walkTopDown().filter { it.isFile && (it.extension == "kt" || it.extension == "java") }.toList() }
        .forEach { source ->
            val code = raftCodeOnly(source.readText())
            val pkg = packagePattern.find(code)?.groupValues?.get(1)
            val runWiths = runWithPattern.findAll(code).toList()
            val classes = declarationPattern.findAll(code).toList()
            var regionStart = 0
            classes.forEachIndexed { index, match ->
                val name = match.groupValues[1]
                val headerStart = match.range.last + 1
                val next = classes.getOrNull(index + 1)?.range?.first ?: code.length
                val brace = code.indexOf('{', headerStart)
                val headerEnd = if (brace < 0 || brace > next) next else brace
                val header = code.substring(headerStart, headerEnd).replace(parensPattern, " ")
                declared += Declared(
                    fqcn = if (pkg == null) name else "$pkg.$name",
                    name = name,
                    runWith = runWiths.lastOrNull { it.range.first in regionStart..match.range.first }?.groupValues?.get(1),
                    supertypes = wordPattern.findAll(header).map { it.value }.toSet(),
                    body = code.substring(match.range.first, next),
                )
                regionStart = headerStart
            }
        }
    val screenshotBases = mutableSetOf("VCaseDesktopTest", "VCaseRunner")
    val screenshotHelpers = setOf("RaftRobolectricScreenshot", "captureRoboImage")
    val skipped = sortedSetOf<String>()
    do {
        val before = skipped.size
        declared.filter { it.fqcn !in skipped && it.name !in screenshotHelpers }.forEach { declaration ->
            val runner = declaration.runWith?.let { arg -> wordPattern.findAll(arg).any { it.value in screenshotBases } } == true
            val supertype = declaration.supertypes.any { it in screenshotBases }
            val callsHelper = wordPattern.findAll(declaration.body).any { it.value in screenshotHelpers }
            if (runner || supertype || callsHelper || declaration.name.endsWith("ScreenshotTest")) {
                skipped += declaration.fqcn
                screenshotBases += declaration.name
            }
        }
    } while (skipped.size != before)
    return skipped
}

// Parse raft.unitTest.includeClassesFile and raft.unitTest.allowedRobolectricClassesFile once up
// front so both skipRobolectric (when allowSelectedRobolectric=true, in either selection_mode=selected
// or selection_mode=full) and includeTestsMatching share the exact same validated class lists.
fun raftParseProjectClassListFile(propertyName: String, rawPath: String): Map<String, List<String>> {
    raftRequestedSharedRoborazziTask()?.let { roborazziTask ->
        throw GradleException(
            "$propertyName cannot be combined with :shared Roborazzi task $roborazziTask"
        )
    }
    val listFile = file(rawPath)
    if (!listFile.isFile) {
        throw GradleException("$propertyName does not exist: ${listFile.absolutePath}")
    }
    val classesByProject = linkedMapOf<String, MutableList<String>>()
    listFile.readLines()
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("#") }
        .forEach { line ->
            val sep = line.indexOf(':', startIndex = 1)
            if (!line.startsWith(":") || sep <= 1 || sep == line.lastIndex) {
                throw GradleException("Invalid $propertyName entry (expected :project:fqcn): $line")
            }
            val projectPath = line.substring(0, sep)
            val fqcn = line.substring(sep + 1)
            classesByProject.getOrPut(projectPath) { mutableListOf() }.add(fqcn)
        }
    return classesByProject
}

val raftIncludeClassesByProject: Map<String, List<String>> =
    if (raftUnitTestIncludeClassesFile != null) {
        raftParseProjectClassListFile("raft.unitTest.includeClassesFile", raftUnitTestIncludeClassesFile)
    } else {
        emptyMap()
    }

val raftAllowedRobolectricClassesByProject: Map<String, List<String>> =
    if (raftUnitTestAllowedRobolectricClassesFile != null) {
        if (!raftAllowSelectedRobolectric) {
            throw GradleException(
                "raft.unitTest.allowedRobolectricClassesFile requires raft.unitTest.allowSelectedRobolectric=true"
            )
        }
        raftParseProjectClassListFile(
            "raft.unitTest.allowedRobolectricClassesFile",
            raftUnitTestAllowedRobolectricClassesFile,
        )
    } else {
        emptyMap()
    }

if (raftAllowSelectedRobolectric) {
    raftRequestedSharedRoborazziTask()?.let { roborazziTask ->
        throw GradleException(
            "raft.unitTest.allowSelectedRobolectric=true cannot be combined with :shared Roborazzi task $roborazziTask"
        )
    }
    if (raftUnitTestIncludeClassesFile == null && raftUnitTestAllowedRobolectricClassesFile == null) {
        throw GradleException(
            "raft.unitTest.allowSelectedRobolectric=true requires raft.unitTest.includeClassesFile or raft.unitTest.allowedRobolectricClassesFile"
        )
    }
}

val raftAndroidUnitTestRoots = mapOf(
    ":shared" to listOf("src/commonTest", "src/androidUnitTest"),
    ":androidApp" to listOf("src/test"),
)

if (raftSkipRobolectric) {
    raftAndroidUnitTestRoots.forEach { (path, roots) ->
        project(path) {
            val selectedClasses = raftIncludeClassesByProject[path].orEmpty().toSet()
            val explicitAllowedRobolectric = raftAllowedRobolectricClassesByProject[path].orEmpty().toSet()
            val candidateAllowedRobolectric =
                when {
                    raftUnitTestAllowedRobolectricClassesFile != null && raftUnitTestIncludeClassesFile != null ->
                        explicitAllowedRobolectric intersect selectedClasses
                    raftUnitTestAllowedRobolectricClassesFile != null ->
                        explicitAllowedRobolectric
                    else ->
                        selectedClasses
                }
            val skippedRobolectricClasses by lazy {
                val sourceRoots = roots.map { file(it) }
                val allRobolectric = raftRobolectricTestClasses(sourceRoots)
                val allowedRobolectric =
                    if (raftAllowSelectedRobolectric && candidateAllowedRobolectric.isNotEmpty()) {
                        val screenshotClasses = raftScreenshotTestClasses(sourceRoots)
                        (allRobolectric intersect candidateAllowedRobolectric) - screenshotClasses
                    } else {
                        emptySet()
                    }
                val skipped = allRobolectric - allowedRobolectric
                if (raftAllowSelectedRobolectric) {
                    logger.lifecycle(
                        "raft.unitTest.skipRobolectric: $path unit tests skip ${skipped.size} Robolectric test classes " +
                            "(allowing ${allowedRobolectric.size} selected non-screenshot Robolectric classes)"
                    )
                } else {
                    logger.lifecycle("raft.unitTest.skipRobolectric: $path unit tests skip ${skipped.size} Robolectric test classes")
                }
                skipped
            }
            tasks.withType(org.gradle.api.tasks.testing.Test::class.java)
                .matching { it.name.endsWith("UnitTest") }
                .configureEach {
                    filter {
                        skippedRobolectricClasses.forEach { excludeTestsMatching(it) }
                        // A module whose tests are all Robolectric is not misconfigured on this tier.
                        isFailOnNoMatchingTests = false
                    }
                    failOnNoDiscoveredTests.set(false)
                }
        }
    }
}

// PR CI Roborazzi / screenshot golden split (#proj-mobile:#340, artin 2026-11-24): screenshot
// golden verification runs post-merge (main, release-*, nightly, merge queue, full-ci, scope=full,
// record_screenshots), never on ordinary PRs. When test.yml passes -Praft.unitTest.skipScreenshots=true,
// :designsystem:desktopTest skips every vcase / screenshot golden class (subclasses of VCaseDesktopTest,
// @RunWith(VCaseRunner), or *ScreenshotTest) while keeping all commonTest unit tests and desktopTest
// Compose UI logic / semantics / interaction tests, and :shared / :androidApp skip every
// RaftRobolectricScreenshot / captureRoboImage / *ScreenshotTest class while keeping non-screenshot
// Robolectric + Compose UI logic tests (used on build/deps PRs and PR-selected UI tests). Unset on
// local runs and on the full tier.
if (raftSkipScreenshots) {
    raftRequestedRoborazziTask()?.let { roborazziTask ->
        throw GradleException(
            "raft.unitTest.skipScreenshots=true cannot be combined with Roborazzi task $roborazziTask"
        )
    }
    project(":designsystem") {
        val screenshotClasses by lazy {
            raftScreenshotTestClasses(
                listOf("src/commonTest", "src/desktopTest", "src/desktopVcase").map { file(it) }
            ).also { classes ->
                logger.lifecycle("raft.unitTest.skipScreenshots: :designsystem desktopTest skips ${classes.size} screenshot test classes")
            }
        }
        afterEvaluate {
            tasks.withType(org.gradle.api.tasks.testing.Test::class.java)
                .matching { it.name == "desktopTest" }
                .configureEach {
                    systemProperty("roborazzi.test.verify", "false")
                    filter {
                        screenshotClasses.forEach { excludeTestsMatching(it) }
                        isFailOnNoMatchingTests = false
                    }
                    failOnNoDiscoveredTests.set(false)
                }
        }
    }
    raftAndroidUnitTestRoots.forEach { (path, roots) ->
        project(path) {
            val screenshotClasses by lazy {
                raftScreenshotTestClasses(roots.map { file(it) }).also { classes ->
                    logger.lifecycle("raft.unitTest.skipScreenshots: $path unit tests skip ${classes.size} screenshot test classes")
                }
            }
            afterEvaluate {
                tasks.withType(org.gradle.api.tasks.testing.Test::class.java)
                    .matching { it.name.endsWith("UnitTest") }
                    .configureEach {
                        systemProperty("roborazzi.test.verify", "false")
                        filter {
                            screenshotClasses.forEach { excludeTestsMatching(it) }
                            isFailOnNoMatchingTests = false
                        }
                        failOnNoDiscoveredTests.set(false)
                    }
            }
        }
    }
}

// Parallel sharded :shared screenshot verification (#proj-mobile:#688): when test.yml
// offloads :shared:verifyRoborazziDebug to the 2-shard android-screenshots job, the android
// job passes -Praft.unitTest.skipSharedScreenshots=true (still allowing :designsystem:verifyRoborazziDesktop
// when design system tests are enabled) while each android-screenshots shard runs
// :shared:verifyRoborazziDebug with -Praft.unitTest.onlyScreenshots=true and deterministic
// shard partitioning over the exact same raftScreenshotTestClasses set.
if (raftSkipSharedScreenshots && !raftSkipScreenshots) {
    raftRequestedSharedRoborazziTask()?.let { roborazziTask ->
        throw GradleException(
            "raft.unitTest.skipSharedScreenshots=true cannot be combined with :shared Roborazzi task $roborazziTask"
        )
    }
    if (raftOnlyScreenshots) {
        throw GradleException("raft.unitTest.skipSharedScreenshots=true cannot be combined with raft.unitTest.onlyScreenshots=true")
    }
    val sharedRoots = raftAndroidUnitTestRoots.getValue(":shared")
    project(":shared") {
        val screenshotClasses by lazy {
            raftScreenshotTestClasses(sharedRoots.map { file(it) }).also { classes ->
                logger.lifecycle("raft.unitTest.skipSharedScreenshots: :shared unit tests skip ${classes.size} screenshot test classes (verified by android-screenshots)")
            }
        }
        afterEvaluate {
            tasks.withType(org.gradle.api.tasks.testing.Test::class.java)
                .matching { it.name.endsWith("UnitTest") }
                .configureEach {
                    systemProperty("roborazzi.test.verify", "false")
                    filter {
                        screenshotClasses.forEach { excludeTestsMatching(it) }
                        isFailOnNoMatchingTests = false
                    }
                    failOnNoDiscoveredTests.set(false)
                }
        }
    }
}

if (raftOnlyScreenshots) {
    if (raftSkipScreenshots || raftSkipSharedScreenshots || raftSkipRobolectric || raftAllowSelectedRobolectric ||
        raftUnitTestIncludeClassesFile != null || raftUnitTestAllowedRobolectricClassesFile != null
    ) {
        throw GradleException("raft.unitTest.onlyScreenshots=true cannot be combined with skip*/selected-class filters")
    }
    if (raftScreenshotShardCount < 1 || raftScreenshotShardIndex !in 0 until raftScreenshotShardCount) {
        throw GradleException(
            "Invalid screenshot shard parameters: index=$raftScreenshotShardIndex count=$raftScreenshotShardCount"
        )
    }
    val sharedRoots = raftAndroidUnitTestRoots.getValue(":shared")
    project(":shared") {
        val shardScreenshots by lazy {
            val allScreenshots = raftScreenshotTestClasses(sharedRoots.map { file(it) }).sorted()
            val selected = allScreenshots.filterIndexed { index, _ -> index % raftScreenshotShardCount == raftScreenshotShardIndex }
            if (selected.isEmpty()) {
                throw GradleException(
                    "raft.unitTest.onlyScreenshots: shard ${raftScreenshotShardIndex + 1}/$raftScreenshotShardCount matched 0 of ${allScreenshots.size} screenshot classes"
                )
            }
            logger.lifecycle(
                "raft.unitTest.onlyScreenshots: :shared shard ${raftScreenshotShardIndex + 1}/$raftScreenshotShardCount runs ${selected.size}/${allScreenshots.size} screenshot test classes"
            )
            selected
        }
        afterEvaluate {
            tasks.withType(org.gradle.api.tasks.testing.Test::class.java)
                .matching { it.name.endsWith("UnitTest") }
                .configureEach {
                    filter {
                        shardScreenshots.forEach { includeTestsMatching(it) }
                        isFailOnNoMatchingTests = true
                    }
                }
        }
    }
}

// PR CI changed-file unit test selection (dm:@artin:#159): on ordinary PRs
// (`android_unit_scope=jvm`), test.yml runs `scripts/ci/select_changed_tests.py` and passes
// `-Praft.unitTest.includeClassesFile=<path>` (when `selection_mode=selected`) listing
// `:<project>:<fqcn>` entries for impacted test classes plus the always-run smoke set
// (`scripts/ci/always_run_smoke_tests.txt`). Gradle intersects `includeTestsMatching` with
// `excludeTestsMatching`, so `skipScreenshots` always excludes screenshot golden classes and
// `skipRobolectric` excludes all Robolectric classes unless `allowSelectedRobolectric=true`
// explicitly exempts the prioritized non-screenshot Robolectric UI classes listed in
// `allowedRobolectricClassesFile` (working in both `selection_mode=selected` and
// `selection_mode=full` where `includeClassesFile` is unset so all plain JVM tests run).
// Unset on local runs, post-merge main/release pushes, nightly, merge queue, and full-tier PRs.
if (raftUnitTestIncludeClassesFile != null) {
    raftIncludeClassesByProject.forEach { (projectPath, classes) ->
        if (classes.isEmpty()) return@forEach
        project(projectPath) {
            afterEvaluate {
                logger.lifecycle(
                    "raft.unitTest.includeClassesFile: $projectPath unit tests include ${classes.size} selected classes"
                )
                tasks.withType(org.gradle.api.tasks.testing.Test::class.java)
                    .matching { it.name.endsWith("UnitTest") }
                    .configureEach {
                        filter {
                            classes.forEach { includeTestsMatching(it) }
                            isFailOnNoMatchingTests = false
                        }
                        failOnNoDiscoveredTests.set(false)
                    }
            }
        }
    }
}
