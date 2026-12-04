"""DEMO ONLY: lets the orchestrator's chaos tests make this replica misbehave.

POST /fault/{mode} with the header X-Fault-Token, only when FAULT_INJECTION=true.
Modes: error (business requests answer 500), slow (business requests wait 2.5 s),
hang (every request waits 5 minutes, health included), leak (keeps 20 MB more memory
every second until the container is killed for memory), reset (back to normal).
The gateway blocks /fault from the internet. Never copy this into a real service.
"""
import asyncio
import hmac
import os
import threading
import time

MODES = {"error", "slow", "hang", "leak", "reset"}


class FaultState:
    def __init__(self, enabled: bool, token: str):
        self.enabled = enabled
        self.token = token
        self.mode = "none"
        self._leaked: list[bytes] = []
        self._leaking = False

    @classmethod
    def from_environment(cls) -> "FaultState":
        return cls(os.getenv("FAULT_INJECTION", "false").lower() == "true", os.getenv("FAULT_TOKEN", ""))

    def token_ok(self, presented: str | None) -> bool:
        return self.enabled and bool(self.token) and presented is not None and hmac.compare_digest(self.token, presented)

    def switch(self, mode: str) -> None:
        if mode == "reset":
            self.mode = "none"
            self._leaked.clear()
            self._leaking = False
        elif mode == "leak":
            self._start_leak()
        else:
            self.mode = mode

    def _start_leak(self) -> None:
        if self._leaking:
            return
        self._leaking = True

        def grow() -> None:
            while self._leaking:
                self._leaked.append(bytearray(20 * 1024 * 1024))
                time.sleep(1)

        threading.Thread(target=grow, daemon=True).start()

    async def before_request(self, is_health: bool) -> int | None:
        """Waits or returns an error status for the current mode; None means carry on."""
        if self.mode == "hang":
            await asyncio.sleep(300)
        elif self.mode == "slow" and not is_health:
            await asyncio.sleep(2.5)
        elif self.mode == "error" and not is_health:
            return 500
        return None
