"""Flashes the PQRelay boards (field hub + gateway) and checks they come up.

    python scripts/flash-hubs.py                     find both boards, flash both, verify
    python scripts/flash-hubs.py --rotate            first replace the link key and hub
                                                     Wi-Fi password in secrets.h (and the
                                                     app's copy in local.properties)
    python scripts/flash-hubs.py --only field        flash just one board
    python scripts/flash-hubs.py --field COM5 --gateway COM6   skip auto-detection
    python scripts/flash-hubs.py --env-suffix ""     nRF24 builds instead of ESP-NOW

Needs: the CP210x USB driver (boards appear as COM ports), PlatformIO
(pip install platformio) and hardware/include/secrets.h. Never commit secrets.h.
Both boards share the link key, so after --rotate flash BOTH, or they stop talking.
"""
import argparse, os, re, secrets, shutil, subprocess, sys, time

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
HW = os.path.join(ROOT, "hardware")
SECRETS = os.path.join(HW, "include", "secrets.h")
LOCAL_PROPS = os.path.join(ROOT, "local.properties")
BAUD = 115200

def say(msg): print(f"\n\033[1m>> {msg}\033[0m", flush=True)
def die(msg): sys.exit(f"   FAIL  {msg}")

def pio(*args, check=True):
    cmd = [sys.executable, "-m", "platformio", *args]
    r = subprocess.run(cmd, cwd=HW)
    if check and r.returncode != 0:
        die("pio " + " ".join(args) + " failed")
    return r.returncode

def serial_ports():
    from serial.tools import list_ports
    return [p.device for p in list_ports.comports() if (p.vid, p.pid) == (0x10C4, 0xEA60)]  # CP2102

def boot_log(port, seconds=6.0):
    """Resets the board (EN via RTS) and returns what it prints while starting."""
    import serial
    with serial.Serial(port, BAUD, timeout=0.2) as s:
        s.dtr = False          # GPIO0 high: run, don't enter the bootloader
        s.rts = True; time.sleep(0.15); s.rts = False
        out, end = b"", time.time() + seconds
        while time.time() < end:
            out += s.read(4096)
    # The ROM prints a few bytes at the wrong baud rate first; keep only readable text.
    text = out.decode("utf-8", "replace")
    return "".join(c for c in text if c.isprintable() or c == "\n")

def identify(ports):
    roles = {}
    for p in ports:
        log = boot_log(p)
        if "field hub" in log:
            roles["field"] = p
        elif re.search(r"gateway|server ->|hub \d+ xfer|WiFi", log, re.I):
            roles.setdefault("gateway", p)
        print(f"   {p}: {'field hub' if roles.get('field') == p else 'gateway?' if roles.get('gateway') == p else 'unknown'}"
              f"  ({log.strip().splitlines()[-1][:70] if log.strip() else 'silent'})")
    unknown = [p for p in ports if p not in roles.values()]
    # Two boards and only one recognised: the other one is the other role.
    if len(ports) == 2 and len(unknown) == 1:
        roles["gateway" if "field" in roles else "field"] = unknown[0]
    return roles

def rotate():
    """New link key and hub Wi-Fi password, in secrets.h and the app's local.properties."""
    text = open(SECRETS, encoding="utf-8").read()
    backup_dir = os.path.join(HW, ".pio")                      # git-ignored
    os.makedirs(backup_dir, exist_ok=True)
    shutil.copy(SECRETS, os.path.join(backup_dir, f"secrets.h.{int(time.time())}.bak"))
    key = ", ".join(f"0x{b:02x}" for b in secrets.token_bytes(32))
    password = "pq-" + secrets.token_hex(6)
    text, n1 = re.subn(r"#define LINK_KEY_HUB1 \{[^}]*\}", f"#define LINK_KEY_HUB1 {{{key}}}", text)
    text, n2 = re.subn(r'#define FIELD_AP_PASS "[^"]*"', f'#define FIELD_AP_PASS "{password}"', text)
    if n1 != 1 or n2 != 1:
        die("couldn't find LINK_KEY_HUB1 / FIELD_AP_PASS in secrets.h")
    open(SECRETS, "w", encoding="utf-8", newline="\n").write(text)
    props = open(LOCAL_PROPS, encoding="utf-8").read() if os.path.exists(LOCAL_PROPS) else ""
    props, n = re.subn(r"(?m)^relayHubPassword=.*$", f"relayHubPassword={password}", props)
    if n == 0:
        props = props.rstrip("\n") + f"\nrelayHubPassword={password}\n"
    open(LOCAL_PROPS, "w", encoding="utf-8", newline="\n").write(props)
    print("   new link key and hub password written (not shown); old secrets.h backed up under hardware/.pio/")
    print("   rebuild and reinstall the app so it knows the new hub password")

def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--field"); ap.add_argument("--gateway")
    ap.add_argument("--only", choices=["field", "gateway"])
    ap.add_argument("--rotate", action="store_true")
    ap.add_argument("--env-suffix", default="_espnow")
    a = ap.parse_args()

    say("Checking the setup")
    if not os.path.exists(SECRETS):
        die("hardware/include/secrets.h is missing (copy secrets.example.h and fill it in)")
    if subprocess.run([sys.executable, "-m", "platformio", "--version"], capture_output=True).returncode:
        die("PlatformIO isn't installed: pip install platformio")
    try:
        ports = serial_ports()
    except ImportError:
        die("pyserial missing: pip install pyserial")
    if not ports and not (a.field or a.gateway):
        die("no CP2102 board on a COM port: install the CP210x driver and replug the boards")
    print(f"   boards on {', '.join(ports) or '(given by hand)'}")

    roles = {k: v for k, v in (("field", a.field), ("gateway", a.gateway)) if v}
    wanted = [a.only] if a.only else ["field", "gateway"]
    if any(r not in roles for r in wanted):
        say("Telling the boards apart from their start-up messages")
        found = identify([p for p in ports if p not in roles.values()])
        for r in wanted:
            roles.setdefault(r, found.get(r))
    missing = [r for r in wanted if not roles.get(r)]
    if missing:
        die(f"couldn't tell which port is the {' and '.join(missing)}; pass --field COMx --gateway COMy")

    if a.rotate:
        if a.only:
            die("--rotate changes the shared link key: flash both boards (leave out --only)")
        say("Replacing the leaked link key and hub password")
        rotate()

    for role in wanted:
        env = role + a.env_suffix
        say(f"Flashing the {role} ({env}) on {roles[role]}")
        # esptool sometimes can't sync right after the port was probed; one retry is enough.
        if pio("run", "-e", env, "-t", "upload", "--upload-port", roles[role], check=False) != 0:
            time.sleep(2)
            pio("run", "-e", env, "-t", "upload", "--upload-port", roles[role])

    say("Checking they come up")
    ok = True
    for role in wanted:
        log = boot_log(roles[role], 10)
        if role == "field":
            good = "field hub" in log and "not found" not in log
        else:
            good = bool(log.strip()) and "LittleFS failed" not in log
        ok &= good
        last = log.strip().splitlines()[-3:] if log.strip() else ["(nothing printed)"]
        print(f"   {'PASS' if good else 'FAIL'}  {role}: " + " | ".join(l.strip()[:60] for l in last))
    if not ok:
        die("a board didn't start cleanly; see its messages above")
    print("\n   both boards flashed. Next: bash scripts/check-all.sh --relay <phone> with a payment waiting")

if __name__ == "__main__":
    main()
