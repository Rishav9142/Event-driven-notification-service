"""Generate disposable credentials, preserving the database password across upgrades."""
from pathlib import Path
import secrets

root = Path(__file__).resolve().parents[1]
path = root / ".env"
keys = ["DB_PASSWORD", "PRODUCER_TOKEN", "RECIPIENT_TOKEN", "SECOND_TOKEN",
        "OPERATOR_TOKEN", "JWT_SECRET", "METRICS_KEY", "GRAFANA_PASSWORD"]
old = path.read_text() if path.exists() else ""
settings = dict(line.split("=", 1) for line in old.splitlines() if "=" in line)
with path.open("a", encoding="ascii") as f:
    path.chmod(0o600)
    if old and not old.endswith("\n"):
        f.write("\n")
    for key in keys:
        if key not in settings:
            settings[key] = secrets.token_hex(32)
            f.write(f"{key}={settings[key]}\n")
secret_dir = root / ".secrets"
secret_dir.mkdir(exist_ok=True, mode=0o700)
# The unprivileged Prometheus container must be able to read the bind-mounted file.
metrics = secret_dir / "metrics"
metrics.write_text(settings["METRICS_KEY"])
metrics.chmod(0o644)
print("Local credentials ready. Keep .env and .secrets private.")
