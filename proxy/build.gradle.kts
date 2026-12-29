import com.github.jengelman.gradle.plugins.shadow.transformers.Log4j2PluginsCacheFileTransformer
import io.papermc.fill.model.BuildChannel

plugins {
    application
    id("velocity-init-manifest")
    alias(libs.plugins.shadow)
    alias(libs.plugins.fill)
}

application {
    mainClass.set("com.velocitypowered.proxy.Velocity")
    applicationDefaultJvmArgs += listOf("-Dvelocity.packet-decode-logging=true")
}

tasks {
    withType<Checkstyle> {
        exclude("**/com/velocitypowered/proxy/protocol/packet/**")
    }

    jar {
        manifest {
            attributes["Implementation-Title"] = "Velocity"
            attributes["Implementation-Vendor"] = "Velocity Contributors"
            attributes["Multi-Release"] = "true"
        }
    }

    shadowJar {
        // The distributed jar: PearlWire-<version>.jar, with Jenkins' build number on development builds
        // (PearlWire-4.4.2-SNAPSHOT-b12.jar). The Jenkinsfile and release.yml pick it up by this name.
        val buildSuffix = providers.environmentVariable("BUILD_NUMBER").orNull
            ?.takeIf { it.isNotBlank() && project.version.toString().endsWith("-SNAPSHOT") }
            ?.let { "-b$it" }
            .orEmpty()
        archiveFileName = "PearlWire-${project.version}$buildSuffix.jar"

        filesMatching("META-INF/org/apache/logging/log4j/core/config/plugins/**") {
            duplicatesStrategy = DuplicatesStrategy.INCLUDE
        }

        transform(Log4j2PluginsCacheFileTransformer::class.java)

        // Keep the notices of all bundled Apache libraries, not only the first one
        listOf("META-INF/NOTICE", "META-INF/NOTICE.txt").forEach {
            filesMatching(it) {
                duplicatesStrategy = DuplicatesStrategy.INCLUDE
            }
            append(it)
        }

        // Exclude Checker Framework annotations
        exclude("org/checkerframework/checker/**")

        relocate("org.bstats", "com.velocitypowered.proxy.bstats")

        // Plugins look up classes in the proxy first, so without this plugins that bundle these
        // libraries would get the versions of the proxy instead of their own.
        listOf(
            // Internals of the Maven Resolver
            "org.apache.commons.codec",
            "org.apache.commons.logging",
            "org.apache.http",
            "org.codehaus.plexus",
            // The Redis client of the server queues
            "org.apache.commons.pool2",
            "redis.clients",
        ).forEach { relocate(it, "org.pearlwire.libs.$it") }

        // Include Configurate 3
        val configurateBuildTask = project(":deprecated-configurate3").tasks.named("shadowJar")
        dependsOn(configurateBuildTask)
        from(zipTree(configurateBuildTask.map { it.outputs.files.singleFile }))
    }

    runShadow {
        workingDir = file("run").also(File::mkdirs)
        standardInput = System.`in`
        jvmArgs("-Dvelocity.packet-decode-logging=true")
    }
    named<JavaExec>("run") {
        workingDir = file("run").also(File::mkdirs)
        standardInput = System.`in` // Doesn't work?
    }
}

val projectVersion = version as String
fill {
    project("velocity")

    build {
        channel = if (projectVersion.endsWith("-SNAPSHOT")) BuildChannel.BETA else BuildChannel.STABLE
        versionFamily("4.0.0")
        version(projectVersion)

        if (versionFamily.get().split(".")[0] != projectVersion.split(".")[0]) {
            throw IllegalArgumentException("Version family does not match project version")
        }

        downloads {
            register("server:default") {
                file = tasks.shadowJar.flatMap { it.archiveFile }
                nameResolver.set { project, _, version, build -> "$project-$version-$build.jar" }
            }
        }
    }
}

dependencies {
    implementation(project(":velocity-api"))

    implementation(libs.crumple)
    implementation(libs.bundles.log4j)
    implementation(libs.kyori.ansi)
    implementation(libs.netty.codec)
    implementation(libs.netty.codec.haproxy)
    implementation(libs.netty.codec.http)
    implementation(libs.netty.handler)
    implementation(libs.netty.transport.native.epoll)
    implementation(variantOf(libs.netty.transport.native.epoll) { classifier("linux-x86_64") })
    implementation(variantOf(libs.netty.transport.native.epoll) { classifier("linux-aarch_64") })
    implementation(libs.netty.transport.native.iouring)
    implementation(variantOf(libs.netty.transport.native.iouring) { classifier("linux-x86_64") })
    implementation(variantOf(libs.netty.transport.native.iouring) { classifier("linux-aarch_64") })
    implementation(libs.netty.transport.native.kqueue)
    implementation(variantOf(libs.netty.transport.native.kqueue) { classifier("osx-x86_64") })
    implementation(variantOf(libs.netty.transport.native.kqueue) { classifier("osx-aarch_64") })

    implementation(libs.jedis) {
        // Only for the JSON commands, which the proxy doesn't use
        exclude("org.json", "json")
    }
    implementation(libs.jopt)
    implementation(platform(libs.pearl.bom))
    implementation(libs.pearl.console.log4j)
    runtimeOnly(libs.jline)
    runtimeOnly(libs.disruptor)
    implementation(libs.fastutil)
    implementation(platform(libs.adventure.bom))
    implementation(libs.adventure.text.serializer.json.legacy.impl)
    implementation(libs.completablefutures)
    implementation(libs.nightconfig)
    implementation(libs.bstats)
    implementation(libs.lmbda)
    implementation(libs.asm)
    implementation(libs.bundles.flare)
    compileOnly(libs.spotbugs.annotations)
    compileOnly(libs.auto.service.annotations)
    testImplementation(libs.mockito)

    annotationProcessor(libs.auto.service)
}
