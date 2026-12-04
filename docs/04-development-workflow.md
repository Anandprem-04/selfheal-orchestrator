# Development workflow

How the team changes the code: from picking up a task to a released image.

## 1. Branches

| Branch | Holds | Rule |
|---|---|---|
| `main` | What works. Every commit has passed CI. | Nobody pushes to it directly. Changes arrive by pull request. |
| `feature/<short-name>` | One task, for example `feature/slack-notifier` | Branch from `main`, keep it short-lived, delete after merge. |
| `fix/<short-name>` | One bug fix | Same as feature branches. |

Set this up once on GitHub: Settings > Branches > Add rule for `main`: require a pull request, require the `ci` checks to pass, require one approval.

## 2. One change, step by step

1. **Pick the task** from the GitHub issue list and assign it to yourself.
2. **Branch**: `git switch main`, `git pull`, `git switch -c feature/my-change`.
3. **Read the module's README** (`orchestrator/README.md`, `gateway/README.md`, `services/<name>/README.md`). It lists every file and says what to update when you change it.
4. **Test first** where you can: add or change the test that shows the new behaviour, see it fail.
5. **Change the code.** Keep these rules:
   - In the orchestrator, only the engine thread changes `Replica` or `ServiceGroup` (use `Engine.submit`).
   - New features start switched off, with a setting and a safe default.
   - New Docker commands go only in `DockerAdapter`, and the socket proxy must allow them.
   - No secrets in code or in committed files. Secrets go in `.env`.
6. **Run the tests**: `scripts\test-all.ps1` (all modules) or the module's own command. If you changed behaviour visible from outside, start the system and run `tests\smoke\smoke-test.ps1`.
7. **Update the docs** in the same pull request: the module README if you added, renamed or removed a file; `docs/02-configuration-reference.md` for a setting; `docs/08-service-readiness-checklist.md` for a label or pre-flight rule; `CHANGELOG.md` under "Unreleased".
8. **Commit** with a message that says what and why, in the present tense:
   `Add Slack notifier for critical alerts` or `Fix crash-loop count after replace`.
9. **Push and open a pull request.** Fill in the template. Link the issue (`Closes #12`).
10. **Review.** One teammate reads the change, runs it if needed, and approves. CI must be green.
11. **Merge** with "Squash and merge", so `main` has one commit per change. Delete the branch.

## 3. The CI pipeline (`.github/workflows/ci.yml`)

The `.github/` folder holds: `workflows/ci.yml` (this pipeline), `workflows/release.yml` (section 4), `dependabot.yml` (section 5), `pull_request_template.md`, `ISSUE_TEMPLATE/bug_report.md`, and `CODEOWNERS`, where you can name who must review each folder (remove the `#` and use real GitHub user names).


Runs on every push to `main` and every pull request.

| Job | Checks | Typical time |
|---|---|---|
| java (×4) | Builds and runs the unit tests of gateway, orchestrator, auth-java, payment-java. The orchestrator's PostgreSQL integration test runs here, with Docker. | 3 to 5 min |
| python | catalogue-python tests | 1 min |
| node | notification-node tests | 1 min |
| php | order-php syntax and checks | under 1 min |
| database | Both schemas applied twice to PostgreSQL 16, then every records SQL statement run | 1 min |
| system | Only if all others pass: builds every image, starts the whole system with Docker Compose, and runs the smoke test with real repairs | 8 to 12 min |

When a job fails, open it on the Actions tab; the failing step shows the error. The `system` job prints `docker compose ps` and the orchestrator's and gateway's last log lines when it fails. Test reports of the Java jobs are kept as downloadable artefacts.

## 4. Releasing

1. Move the "Unreleased" part of `CHANGELOG.md` under a new version heading, for example `## 1.1.0 - 2027-01-15`.
2. Change the version in the module `pom.xml` files and the `image:` tags in `docker-compose.yml` if they changed.
3. Merge to `main`, then tag: `git tag v1.1.0` and `git push origin v1.1.0`.
4. The `release` workflow builds every image and publishes it to GitHub Container Registry as `ghcr.io/<owner>/selfheal-<name>:v1.1.0`.

To run released images on a server instead of building there, replace each `build:` line in a copy of `docker-compose.yml` with the published `image:`.

## 5. Keeping libraries up to date

Dependabot (`.github/dependabot.yml`) opens a pull request when a library, base image or GitHub action has a new version. CI tests it like any other change. Merge patch and minor updates when green; read the release notes before merging a major update (for example Spring Boot 4).

## 6. Common tasks

**Add a new business service under the orchestrator's care**: give it a health URL (`docs/08-service-readiness-checklist.md`, section 1), add it to `docker-compose.yml` with the labels, run `docker compose up -d --build`, and check the dashboard's pre-flight findings.

**Add an alert channel** (for example Slack): create `notify/SlackNotifier.java` implementing `Notifier`, add its settings (off by default), add it to the list in `OrchestratorConfig.alertService`, test it with a fake HTTP server.

**Add a recovery action**: see `orchestrator/README.md`, "Adding an action".

**Change a detection rule**: change `FailureDetectorTest` first, then `FailureDetector`, then the table in `docs/03-architecture-overview.md` if a rule changed meaning.

**Change the database schema**: add a new numbered file, for example `database/postgres/records/02_add_column.sql`, with `IF NOT EXISTS` statements. Existing databases do not run init files again, so also run it by hand: `docker compose exec -T records-db psql -U selfheal -d selfheal < database/postgres/records/02_add_column.sql`. Update `docs/06-database.md` and `tests/database/check_records_sql.py`.
