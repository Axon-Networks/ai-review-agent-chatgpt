Build
=====

Requirements:

* JDK 21 or newer
* Maven 3.9.x
* Node.js 18 or newer (no npm packages are required)

Build and verify the single plugin JAR:

```
mvn clean verify
```

The artifact is written to:

```
target/ai-review-agent-chatgpt.jar
```

The Maven verify phase runs the Java and dependency-free JavaScript tests, then
checks that the archive contains the native Review Agent JavaScript,
documentation, and Apache-2.0 license and does not accidentally embed Gerrit API
classes.

The frontend harness can also be run directly with:

```
node src/test/js/review-agent.test.cjs
```
