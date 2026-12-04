# Getting started on Windows

This guide sets the project up on a Windows 11 computer with Docker Desktop, from an empty folder to a running system with a working dashboard and a passing smoke test. It is written for the machine the project was planned on: Windows 11 Home, Java 17.0.12, Docker Desktop 4.47 with the WSL 2 engine, Git 2.51, 16 GB of memory. Other Windows 10 or 11 machines with Docker Desktop work the same way.

Time needed: about 30 minutes, most of it the first image build.

## What you need

| Tool | Needed for | Your machine |
|---|---|---|
| Docker Desktop with Docker Compose v2 | Running everything | 4.47, Compose v2.39: ready |
| Java 17 or newer | Building and testing the Java modules outside Docker | 17.0.12: ready |
| Git | Version control, the CI pipeline | 2.51: ready |
| Maven | Not needed. The project's `mvnw.cmd` downloads it on first use | not installed: fine |
| Tomcat | Not needed. Each Spring Boot module has its own embedded server | Tomcat 10.1 installed, stopped, set to Manual: fine, leave it stopped |
| Python, Node.js, PHP | Not needed on the computer. Their tests run inside Docker | |
| Free memory | About 4 GB while everything runs | 16 GB: fine |
| Free disk | About 15 GB for images and build cache | 148 GB free: fine |

Run `powershell -ExecutionPolicy Bypass -File scripts\check-system.ps1` at any time to see this for your computer.

## Step 1: Docker Desktop settings (once)

1. Open Docker Desktop and wait until the bottom-left corner says **Engine running**. The engine only runs while Docker Desktop is open; every `docker` command fails with "cannot find the file specified" when it is closed.
2. **Settings > General**: switch on **Start Docker Desktop when you sign in to your computer**. Keep **Use the WSL 2 based engine** on.
3. **Settings > Resources**: nothing to change. On Windows Home, Docker uses WSL 2, which can use half of your memory (about 7.8 GB). The whole system needs about 4 GB.
4. Check from PowerShell:

   ```powershell
   docker context show          # should print desktop-linux
   docker run --rm hello-world  # should print "Hello from Docker!"
   ```

   If `docker context show` prints `default`, run `docker context use desktop-linux`.

Optional, only if you want to cap the memory WSL may use: create `C:\Users\<you>\.wslconfig` with these lines, then run `wsl --shutdown` and start Docker Desktop again.

```ini
[wsl2]
memory=8GB
```

## Step 2: Unpack the project

1. Unzip `selfheal-orchestrator.zip` into a short path without spaces, for example `C:\dev\selfheal-orchestrator`. Long paths inside OneDrive or Desktop folders can make Docker builds slower.
2. Open PowerShell in that folder (`cd C:\dev\selfheal-orchestrator`).

If you will push it to GitHub, run this once after `git init`, so the shell scripts keep their "executable" mark on Linux:

```powershell
git init
git add .
git update-index --chmod=+x mvnw scripts/setup.sh scripts/test-all.sh tests/smoke/smoke-test.sh
git commit -m "Initial import"
```

## Step 3: Create your settings file `.env`

```powershell
powershell -ExecutionPolicy Bypass -File scripts\setup.ps1
```

This copies `.env.example` to `.env` and puts a fresh random value in every secret: the control token shared by the orchestrator and gateway, the status API token, the dashboard password, both database passwords, the token-signing secret of the demo services, and the fault token. It prints the dashboard password; you can always find it again in `.env`.

`.env` is the **external configuration file** for everything secret or specific to your computer. It never goes into Git (it is in `.gitignore`). Each line is explained in `02-configuration-reference.md`. The settings you are most likely to change:

| Setting in `.env` | Default | Change it when |
|---|---|---|
| `GATEWAY_PORT`, `DASHBOARD_PORT`, `MAILPIT_PORT` | 8080, 9090, 8025 | One of these ports is already used on your computer |
| `DASHBOARD_VIEWER_PASSWORD` | empty (no viewer login) | You want a read-only login for someone else |
| `SMTP_*`, `ALERT_EMAIL_TO` | Mailpit, a local test inbox | You want real emails (step 6) |
| `CHAOS_ENABLED`, `FAULT_INJECTION` | true | Always **false** on a real server |

The second, optional external file is `config/orchestrator.yml`, for orchestrator settings that are not secret, such as check intervals or brake limits. It is described in `02-configuration-reference.md`, section 3.

## Step 4: Build and start everything

```powershell
docker compose up -d --build
```

The first build downloads base images and Maven libraries and takes 5 to 10 minutes. Later starts take seconds. Then:

```powershell
docker compose ps
```

You should see 15 containers: socket-proxy, records-db, orchestrator, gateway, mailpit, shop-db, two each of auth, catalogue, orders and payment, and one notification. The Java services need up to a minute to finish starting.

## Step 5: Look at it

| Open | What you see |
|---|---|
| http://localhost:9090 | The **dashboard**. Sign in as `admin` with the password from `.env`. After about a minute every service shows **healthy**. |
| http://localhost:8080/api/catalogue/products | The shop's products, through the **gateway** |
| http://localhost:8025 | **Mailpit**, the test inbox where alert emails arrive |

On the dashboard, with chaos tests switched on, each replica has buttons. Press **crash** on `selfheal-catalogue-1`: within a second it turns failed, a popup appears, the decision table shows "REROUTE" with the cost of every option, and within about 20 seconds the replica is healthy again. A grouped email arrives in Mailpit.

## Step 6: Real alert emails (optional)

Mailpit catches every email on your computer, so nothing is sent out while you test. To receive alerts in a real mailbox, for example Gmail:

1. In your Google account, switch on 2-step verification, then create an **app password** (Google Account > Security > App passwords). You get 16 letters.
2. In `.env`:

   ```ini
   SMTP_HOST=smtp.gmail.com
   SMTP_PORT=587
   SMTP_AUTH=true
   SMTP_STARTTLS=true
   SMTP_USERNAME=your.name@gmail.com
   SMTP_PASSWORD=the16letterapppassword
   ALERT_EMAIL_FROM=your.name@gmail.com
   ALERT_EMAIL_TO=your.name@gmail.com,teammate@example.com
   ```

3. `docker compose up -d orchestrator` to apply.

Never use your normal Gmail password here, and never commit `.env`.

## Step 7: Run the tests

**Every unit test of every module**, with only Docker needed:

```powershell
powershell -ExecutionPolicy Bypass -File scripts\test-all.ps1
```

The first run downloads the build images and libraries (a few minutes); later runs reuse a cache volume.

**The smoke test** against the running system, including real repairs:

```powershell
powershell -ExecutionPolicy Bypass -File tests\smoke\smoke-test.ps1
```

It waits until everything is healthy, places an order and pays twice with the same key, crashes a catalogue replica, freezes an orders replica and stops another on purpose, and checks that each is handled correctly. It prints a table and saves the result in `tests\smoke\results\`.

**Only the Java modules, without Docker**, using your installed Java 17:

```powershell
.\mvnw.cmd verify
```

## Step 8: Open the code in an editor

**IntelliJ IDEA** (Community Edition is enough): File > Open, choose the project folder, and accept "Load Maven projects". It uses its own Maven, finds your JDK 17, and lists the four Java modules. Run a test class with the green arrow next to it.

**VS Code**: install the "Extension Pack for Java", "Python" and "REST Client" extensions. Open the folder. `tests\http\requests.http` then shows a "Send Request" link above every request.

## Daily commands

| Do this | Command |
|---|---|
| Start everything | `docker compose up -d` |
| Stop everything, keep data | `docker compose down` |
| Rebuild after changing code | `docker compose up -d --build` (or only one: `docker compose up -d --build orchestrator`) |
| Follow the orchestrator's log | `docker compose logs -f orchestrator` |
| See a service's replicas | `docker compose ps catalogue` |
| Start a replica that was stopped | `docker start selfheal-catalogue-2` |
| Look inside the databases | `docker compose -f docker-compose.yml -f docker-compose.dev.yml up -d`, then connect DBeaver or pgAdmin to `localhost:5432` (shop) and `localhost:5433` (records) |
| Start again from nothing (deletes both databases) | `docker compose down -v` then `docker compose up -d --build` |

## If something goes wrong

See `07-troubleshooting.md`. The most common causes on Windows are: Docker Desktop is not open; a port is already in use (change it in `.env`); `.env` was edited in a program that saved it with a byte-order mark (open it in VS Code and choose "Save with Encoding > UTF-8").
