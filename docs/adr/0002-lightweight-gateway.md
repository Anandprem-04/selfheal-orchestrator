# ADR 0002: A small plain-Java gateway instead of Spring Cloud Gateway

Status: accepted, December 2026

## Context

Architecture v3 named Spring Cloud Gateway with LoadBalancer and Resilience4j. The gateway is on every customer request. What it must do is narrow: route by path prefix to a list of replicas pushed by the orchestrator, skip replicas that fail (circuit breaker), retry GET only, limit request rates, block internal paths, and report figures.

## Decision

The gateway is about 1,600 lines of Java 17, comments included, using the JDK's own HTTP server and client, plus Jackson for JSON. Every behaviour has a unit or integration test (32 tests). The contract with the orchestrator is unchanged: `POST /internal/instances` with the healthy list, `POST /internal/metrics` with the figures.

## Consequences

It starts in under a second, uses little memory, and has one dependency to keep updated. It does not support WebSockets or HTTP/2 and buffers request bodies up to 10 MB, which is acceptable for small-scale JSON APIs, the project's target. If those are needed, a different gateway (Spring Cloud Gateway, Envoy, nginx with a small sync script) can implement the same two endpoints without any change to the orchestrator.
