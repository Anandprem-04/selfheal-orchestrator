# Contributing

1. Read [docs/04-development-workflow.md](docs/04-development-workflow.md): branches, pull requests, CI.
2. Read the README of the module you will change; it explains every file and what to update with it.
3. Work on a `feature/...` or `fix/...` branch, add or change tests, run `scripts\test-all.ps1`.
4. Update the module README, the configuration reference and `CHANGELOG.md` in the same pull request.
5. Open a pull request using the template. One approval and green CI are needed to merge.

Code style: Java follows the existing files (4 spaces, no wildcard imports, comments that say why); Python follows PEP 8; JavaScript and PHP follow the existing files. `.editorconfig` sets indentation and line endings for most editors.
