# Agent Instructions & Project Constraints

## 1. Core Java Guidelines
* **Effective Java Standard:** Strictly follow the design patterns, best practices, and idioms outlined in the latest edition of *Effective Java* (Joshua Bloch).
* **Architecture & Design:**
  * **First-class object-oriented boundaries:** Define explicit, focused interfaces and small domain types at module boundaries (persistence, transactions, transport, and services). Keep collaborators decoupled and cohesive.
  * **Composition over inheritance:** Favor composing behavior from small collaborators and interfaces rather than extending concrete base classes. Mark concrete classes `final` or seal type hierarchies (`sealed interface` / `record`) unless designed and documented for extension.
  * **Functional core, imperative shell:** Isolate pure business rules, validations, and state transitions in side-effect-free functions operating on immutable inputs and returning immutable results. Keep the imperative shell (transactions, JDBC I/O, clocks, MCP tools, HTTP/SSE adapters) thin and focused on orchestration and side effects.
* **Code Style & Quality:**
  * Follow the Java and Groovy formatting rules defined in `java_groovy_code_style.xml` (Allman braces on new lines, `else`/`catch`/`finally` on new lines, spaces inside non-empty parentheses/brackets/annotation parentheses, no space before control-flow parentheses such as `if( ... )` / `for( ... )` / `try( ... )`, always use braces on control-flow blocks, avoid wildcard imports).
  * Prioritize immutability (`final` fields, unmodifiable collections, records where applicable).
  * Favor static factory methods over public constructors when appropriate.
  * Minimize accessibility of classes, methods, and members.
  * Avoid raw types, unnecessary object creation, and premature optimizations.
  * Use proper exception handling (never swallow exceptions, favor standard runtime exceptions).
* **Build, Encoding & Testing Standards:**
  * Encode all source code, build scripts, SQL migrations, web assets, and documentation in `UTF-8`.
  * Compile all Java code (main and test) with `-Werror` and `-Xlint:all`.
  * Use the **Spock Framework** for unit tests wherever possible (especially against the functional core and service boundaries), using JUnit 5 `@QuarkusTest` for container/integration tests.

## 2. Git & Version Control Constraints (Strict Enforcement)
* **No Commits:** You are strictly forbidden from executing `git commit` or committing changes under any circumstances.
* **No Remote Operations:** You are strictly forbidden from executing network-based Git commands, including but not limited to:
  * `git fetch`
  * `git pull`
  * `git push`
* **Local Scope Only:** You may stage, inspect, or modify files locally as requested, but all version control lifecycle steps (committing, fetching, pushing) are reserved exclusively for the developer.

## 3. Code Review Standards
- Before reporting a bug, race condition, or resource leak, trace and cite the complete call chain across modules/repositories (`ClassName#methodName` with file paths and line numbers).
- Verify actual third-party library and framework behavior from source or dependency contracts rather than assuming default timeout, retry, or pooling semantics.
- Do not report theoretical edge cases unless you can demonstrate a concrete, reachable execution path that triggers the failure under normal or plausible fault conditions.
- Distinguish between confirmed defects, defensive hardening suggestions, and style/readability notes.

## 4. Technical Documentation Standards
*All technical documentation—including Markdown files (`.md`), Javadoc comments, architecture notes, and inline documentation—must strictly follow the **Google Developer Documentation Style Guide**.*

### Tone, Voice & Style
* **Second Person & Active Voice:** Address the reader as "you". Use active voice so responsibility is explicit (e.g., "The handler processes the payload" instead of "The payload is processed by the handler").
* **Present Tense:** Write in the present tense (e.g., "The method returns..." rather than "The method will return...").
* **Sentence Case Headings:** Use **sentence case** for all document titles, section headers, and table headers (e.g., `## System architecture` instead of `## System Architecture`).
* **Formatting Conventions:**
  * Use numbered lists strictly for sequential, step-by-step procedures.
  * Use bulleted lists for non-sequential items.
  * Format code, class names, method names, fields, variables, and file paths in `code font`.
  * Format UI elements or key interface terms in **bold font**.

### Structure & Language Clarity
* **Conditions Before Actions:** Place prerequisites or conditional clauses before the command or instruction (e.g., "To prevent memory leaks, close the stream" rather than "Close the stream to prevent memory leaks").
* **Inclusive & Clear Terminology:** Avoid metaphors, idioms, or outdated terms. Use standard industry phrasing (e.g., "primary/secondary", "allowlist/denylist").
* **No Speculative or Fluffy Content:** Avoid pre-announcing features, vague timeline promises, or conversational filler. Document only verified, actionable behavior and current implementation state.

### Javadoc Specifics
* **First Sentence Summary:** The first sentence of a Javadoc block must be a concise, standalone summary ending with a period.
* **Standard Tags:** Consistently use `@param`, `@return`, `@throws`, and `@deprecated` (always specifying the replacement).
* **Contracts & Safety:** Explicitly document preconditions, postconditions, and thread-safety expectations (e.g., `@ThreadSafe`, `@Immutable`, or stating explicit thread-safety limitations).
