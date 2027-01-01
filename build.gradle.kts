import org.jetbrains.intellij.platform.gradle.IntelliJPlatformType
import org.jetbrains.intellij.platform.gradle.TestFrameworkType
import org.jetbrains.intellij.platform.gradle.tasks.VerifyPluginTask

plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.intellij.platform")
    id("org.jetbrains.changelog")
}

dependencies {
    testImplementation("junit:junit:4.13.2")

    intellijPlatform {
        intellijIdea("2025.2.6.2")
        // Optional at runtime (plugin.xml): ```mermaid blocks in Markdown files.
        bundledPlugin("org.intellij.plugins.markdown")
        // Optional at runtime (plugin.xml): comparing a diagram with a branch or a revision.
        bundledPlugin("Git4Idea")
        // Markdown injects code into ```fences from a module that needs IntelliLang, bundled and on in every real
        // IDE; tests have to load it themselves.
        testBundledPlugin("org.intellij.intelliLang")

        // Add bundledPlugin(...) lines here only for what this plugin
        // actually depends on (e.g. "com.intellij.java",
        // "org.jetbrains.kotlin", "org.jetbrains.plugins.yaml") --
        // this is the confirmed pattern for this dependency shape.

        testFramework(TestFrameworkType.Platform)
    }
}

intellijPlatform {
    pluginConfiguration {
        ideaVersion {
            // 243 = 2024.3, so as not to exclude the real installed base.
            sinceBuild = "243"
            untilBuild = provider { null }
        }
    }

    // Same tooling bug as every other Gap Hunter Labs plugin (Gradle 9.5 +
    // IntelliJ Platform Gradle Plugin 2.16 + IDE 2025.2.6.2): the
    // bytecode instrumenter fails with "instrumentIdeaExtensions
    // doesn't support the nested element". Not required for
    // build/test/verifyPlugin.
    instrumentCode = false

    // Catch experimental/internal API usage locally, before Marketplace's
    // own verifier flags it post-upload. Never relax this list without a
    // documented exception.
    pluginVerification {
        failureLevel = listOf(
            VerifyPluginTask.FailureLevel.COMPATIBILITY_PROBLEMS,
            VerifyPluginTask.FailureLevel.INTERNAL_API_USAGES,
            VerifyPluginTask.FailureLevel.OVERRIDE_ONLY_API_USAGES,
            VerifyPluginTask.FailureLevel.EXPERIMENTAL_API_USAGES,
            VerifyPluginTask.FailureLevel.SCHEDULED_FOR_REMOVAL_API_USAGES,
        )
    }

    // Same pattern as ansible-companion/api-security-companion/
    // openapi-companion: token+cert live only in the local, non-repo
    // ~/.gradle/gradle.properties (self-signed cert generated once for
    // the whole catalog, 10-year validity) -- never in this file.
    publishing {
        token.set(providers.gradleProperty("gapHunterLabs.marketplace.token"))
    }

    signing {
        certificateChain.set(providers.gradleProperty("gapHunterLabs.marketplace.certificateChain"))
        privateKey.set(providers.gradleProperty("gapHunterLabs.marketplace.privateKey"))
        password.set(providers.gradleProperty("gapHunterLabs.marketplace.privateKeyPassword"))
    }
}

// Heavy stress tests (MermaidCheckerStressTest) are skipped unless the build is run with
// -Pstress=true; the property is a task input, so turning it on reruns the tests.
tasks.test {
    val stress = providers.gradleProperty("stress").orElse("false")
    inputs.property("mermaidStress", stress)
    systemProperty("mermaid.stress", stress.get())
    // DiagramRendererTest drives a real off-screen browser, also where the tests run without a display.
    systemProperty("ide.browser.jcef.headless.enabled", "true")
}

// Manual coexistence check: IntelliJ IDEA 2026.2 bundles JetBrains's own
// Mermaid plugin, which the default runIde IDE (2025.2) doesn't have.
// `./gradlew runIdeWithBundledMermaid` starts that IDE with this plugin
// installed next to it.
intellijPlatformTesting {
    runIde {
        register("runIdeWithBundledMermaid") {
            type = IntelliJPlatformType.IntellijIdea
            version = "2026.2.3"
        }
    }
}

// Local testing of the Pro features: a sandbox IDE has no Marketplace
// license. The switch that opens them (src/devSandbox) is compiled only with
// `-PdevSandbox=true`, which only local runIde sessions pass; every other
// build -- tests, buildPlugin, signPlugin, publishPlugin -- compiles the
// always-closed version in src/release, so the published plugin never
// contains it.
val devSandbox = providers.gradleProperty("devSandbox").orNull == "true"
kotlin.sourceSets["main"].kotlin.srcDir(if (devSandbox) "src/devSandbox/kotlin" else "src/release/kotlin")
kotlin.sourceSets["test"].kotlin.srcDir(if (devSandbox) "src/devSandboxTest/kotlin" else "src/releaseTest/kotlin")
if (devSandbox) {
    tasks.withType<JavaExec>().matching { it.name.startsWith("runIde") }.configureEach {
        jvmArgs("-Dmermaidcompanion.pro.dev=true")
    }
}
