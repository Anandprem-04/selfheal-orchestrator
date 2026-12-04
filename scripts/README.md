# Scripts

| Script | What it does |
|---|---|
| `setup.ps1` / `setup.sh` | Creates `.env` from `.env.example` with a random value for every secret, and prints the dashboard password. Run once. |
| `check-system.ps1` | Shows Java, Docker, Compose, Git, memory, free disk, and whether ports 8080, 9090 and 8025 are free. |
| `test-all.ps1` / `test-all.sh` | Runs the unit tests of all seven modules inside Docker containers, so only Docker is needed. |

Windows: run PowerShell scripts with `powershell -ExecutionPolicy Bypass -File scripts\<name>.ps1` from the project folder.
