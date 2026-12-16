plugins {
    kotlin("jvm")
}

// bytecode for java 17, which android's build tools read; any newer JDK can build it
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}
kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    // compile only: the app brings onnxruntime-android, the tests bring the desktop jar. Same ai.onnxruntime API.
    compileOnly("com.microsoft.onnxruntime:onnxruntime:1.32.0")
    testImplementation("com.microsoft.onnxruntime:onnxruntime:1.32.0")
    testImplementation(kotlin("test"))
    testImplementation("org.json:json:20260814") // reads the parity fixtures
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
    // the parity fixtures and the model sit outside the module; tests skip themselves when they're absent
    systemProperty("qenlo.fixtures", rootProject.file("engine/src/test/resources/fixtures").absolutePath)
    System.getenv("QENLO_MODEL_DIR")?.let { systemProperty("qenlo.model", it) }
    System.getenv("QENLO_REFERENCE_VECTORS")?.let { systemProperty("qenlo.reference", it) }
    maxHeapSize = "2g"
    testLogging { events("failed"); showStandardStreams = true; exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}

// gradle :engine:bench -Pargs="longmemeval_s.json MODEL_DIR [questions] [model file]": LongMemEval-S recall
tasks.register<JavaExec>("bench") {
    dependsOn("testClasses")
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("dev.a3ro.qenlomemory.engine.LmeBenchKt")
    args = (project.findProperty("args") as String? ?: "").split(" ").filter { it.isNotBlank() }
    maxHeapSize = "8g"
}
