# keepAlive

`keepAlive=true` keeps a JVM running after the application has finished, so you can watch it idle
through the live report server. It is opt-in and needs `port=`.

```
-javaagent:jvm-hotpath-agent.jar=port=8085,keepAlive=true,...
```

## Behaviour

- **Needs the server.** Without a running live server (`port=` unset, or the port is taken) the agent
  logs `keepAlive=true requires the live report server ... Ignoring keepAlive.` and the JVM exits as
  it would without the agent. Pinning a finished JVM that nothing can observe is never useful.
- **How it holds the JVM.** One non-daemon thread, `JvmHotpath-KeepAlive`, parks on a latch. No
  polling and no logging; with `keepAlive=false` no thread exists.
- **Stopping.** Ctrl-C or SIGTERM. The shutdown hook releases the thread, flushes, writes the `FINAL`
  report and stops the server. The process exits with 143 after SIGTERM.

## What it is not for

Keeping an application alive that has only daemon threads left. `ScheduledKeepAliveIT` measured it:

| Application | Stays up after `main` returns |
| --- | --- |
| Micronaut 4 / 5, `@Scheduled`, no server | Yes, by itself: the scheduler's threads are non-daemon |
| Spring Boot 4, `@Scheduled`, platform threads | Yes, by itself |
| Spring Boot 4, `@Scheduled`, `spring.threads.virtual.enabled=true` | No: virtual threads are daemons. Use Spring's `spring.main.keep-alive=true` |

`keepAlive` holds the virtual-thread Spring application only while the live server runs, which is
its purpose, not a substitute for `spring.main.keep-alive`.

## History

The first agent (`daeffc0`) kept the JVM alive unconditionally with a heartbeat that printed every
30 s, default on. `2ef03c8` removed the heartbeat but kept the option, so it did nothing through
0.2.10. 0.3.0 restored it as above: opt-in, server-gated, silent.
