"""Wait for the isolated Android emulator IME to catch up before testing first focus."""
import os
import re
import subprocess
import sys
import time


def shell(*args):
    return subprocess.check_output([os.environ.get("ADB", "adb"), "-s", sys.argv[1],
                                    "shell", *args], text=True, encoding="utf8",
                                   errors="replace", timeout=8).strip()


def main():
    if len(sys.argv) != 2 or shell("getprop", "ro.hardware") != "ranchu":
        sys.exit("Usage: python tools/ui-wait-ime.py <isolated emulator serial>")
    if "keysexposed-qwerty" not in shell("am", "get-config"):
        print("No exposed hardware keyboard")
        return
    if shell("settings", "get", "secure", "show_ime_with_hard_keyboard") != "1":
        sys.exit("Enable the software keyboard on the test emulator before running the IME test")
    # A recent secure setting write can remain pending in a background IME.
    # Only the AOSP emulator exposes this diagnostic. Never focus a field here.
    started = time.monotonic()
    last = None
    while time.monotonic() - started < 20:
        info = shell("dumpsys", "input_method")
        state = re.search(r"mShowImeWithHardKeyboard=(\d+)", info)
        if not state:
            # The IME service may still be starting after boot_completed.
            time.sleep(.35)
            continue
        value = state.group(1)
        if value != last:
            print(f"{time.monotonic()-started:.2f} s  IME keyboard setting observer = {value}")
            last = value
        if value == "2":
            return
        time.sleep(.35)
    if last is None:
        sys.exit("IME observer unavailable. Check the test keyboard before timing first focus.")
    sys.exit("Keyboard setting not applied by the emulator IME")


if __name__ == "__main__":
    main()
