plugins {
    java
    groovy
    id("io.quarkus")
}

repositories {
    mavenCentral()
    mavenLocal()
}

val quarkusPlatformGroupId = providers.gradleProperty("quarkusPlatformGroupId").get()
val quarkusPlatformArtifactId = providers.gradleProperty("quarkusPlatformArtifactId").get()
val quarkusPlatformVersion = providers.gradleProperty("quarkusPlatformVersion").get()

dependencies {
    implementation(enforcedPlatform("${quarkusPlatformGroupId}:${quarkusPlatformArtifactId}:${quarkusPlatformVersion}"))
    implementation(enforcedPlatform("${quarkusPlatformGroupId}:quarkus-mcp-server-bom:${quarkusPlatformVersion}"))
    implementation("io.quarkus:quarkus-rest")
    implementation("io.quarkus:quarkus-rest-jackson")
    implementation("io.quarkus:quarkus-agroal")
    implementation("io.quarkus:quarkus-narayana-jta")
    implementation("io.quarkus:quarkus-flyway")
    implementation("io.quarkiverse.mcp:quarkus-mcp-server-http")
    implementation("io.quarkus:quarkus-arc")
    implementation("org.xerial:sqlite-jdbc:3.54.1.0")

    // Resolve annotations referenced by Vert.x HTTP and MicroProfile Config during strict compilation.
    compileOnly("io.vertx:vertx-codegen") { isTransitive = false }
    testCompileOnly("org.osgi:org.osgi.annotation.bundle:2.0.0")
    compileOnly("org.osgi:org.osgi.annotation.bundle:2.0.0")

    testImplementation("io.quarkus:quarkus-junit")
    testImplementation("io.rest-assured:rest-assured")
    testImplementation("org.apache.groovy:groovy")
    testImplementation("org.spockframework:spock-core:2.5-groovy-5.0")
}

group = "com.aidashboard"
version = "1.0.0-SNAPSHOT"

java {
    sourceCompatibility = JavaVersion.VERSION_25
    targetCompatibility = JavaVersion.VERSION_25
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.compilerArgs.addAll(listOf("-Werror", "-Xlint:all", "-parameters"))
}

tasks.withType<GroovyCompile>().configureEach {
    options.encoding = "UTF-8"
    groovyOptions.encoding = "UTF-8"
}

tasks.withType<Javadoc>().configureEach {
    options.encoding = "UTF-8"
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    jvmArgs("--enable-native-access=ALL-UNNAMED")
    systemProperty("file.encoding", "UTF-8")
    systemProperty("java.util.logging.manager", "org.jboss.logmanager.LogManager")
}
