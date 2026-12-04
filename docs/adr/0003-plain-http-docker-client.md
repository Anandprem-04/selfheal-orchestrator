# ADR 0003: Plain HTTP calls to Docker instead of a Docker library

Status: accepted, December 2026

## Context

The orchestrator needs about 15 Docker API calls. Security risk SEC-01 says Docker socket access equals root on the server, so the exact commands sent matter, and the socket proxy allows only a short list.

## Decision

`DockerApiClient` makes plain HTTP calls with the JDK's client to the socket proxy. `DockerAdapter` contains every command, with a table of them at the top of the file. `DockerJson` turns the answers into the orchestrator's own types and is tested with saved Docker answers.

## Consequences

Anyone can review every command in one file. There is no library version to keep in step with Docker. New commands must be added by hand, which is intended: each one should be a conscious choice, matched by the socket proxy's allow-list in `docker-compose.yml`.
