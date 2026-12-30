# duckdb-kmp

Kotlin Multiplatform bindings for [DuckDB](https://duckdb.org/), pinned to
DuckDB **v2.0.1** (commit `8d78114e90a53823803660bf821f6073ac87da8c`).

Supports JVM, Android (JVM + Native), macOS, iOS, tvOS, watchOS, Linux,
Windows, JavaScript and WebAssembly.

## Installation

```kotlin
dependencies {
    implementation("cn.enaium.duckdb:duckdb-kmp:1.0.0-fixed.2.0.1")
}
```

 Gradle's Kotlin Multiplatform resolution picks the matching platform artifact.
 The JVM variant brings the per-OS/architecture JNI runtime artifacts
 automatically.

### Web (npm)

The standalone WebAssembly module and JS glue are also published as
`@enaium/duckdb-kmp`:

```js
import { initDuckDBKmp } from '@enaium/duckdb-kmp'
await initDuckDBKmp()
```

## Usage

```kotlin
import cn.enaium.duckdb.DuckDB

fun main() {
    DuckDB.open().use { database -> // ":memory:"; pass a path for a file database
        database.connect().use { connection ->
            connection.execute("CREATE TABLE people (id INTEGER, name VARCHAR, score DOUBLE)")
            connection.execute("INSERT INTO people VALUES (1, 'Alice', 9.5), (2, 'Bob', NULL)")

            val result = connection.query("SELECT id, name, score FROM people ORDER BY id")
            for (row in result.rows) println(row)
            println(result.value(1, "name"))

            // Prepared statements use 1-based parameter indices.
            connection.prepare("SELECT name FROM people WHERE id = ?").use { statement ->
                statement.bind(1, 2)
                println(statement.execute().rows[0][0])
            }

            // Fast bulk inserts.
            connection.appender("people").use { appender ->
                appender.append(3)
                appender.append("Carol")
                appender.append(7.25)
                appender.endRow()
                appender.flush()
            }
        }
    }
}
```

Supported targets, API/value model, platform notes, build instructions and
publishing details are documented in [AGENTS.md](AGENTS.md).

## License

MIT. DuckDB is licensed under the MIT License.
