"""Developer helper for the dedicated emulator; never selects a physical phone."""
import re
import subprocess
import sys
import xml.etree.ElementTree as ET

ADB = "D:/CodexTools/android/sdk/platform-tools/adb.exe"
SERIAL = "emulator-5556"


def adb(*args):
    return subprocess.check_output([ADB, "-s", SERIAL, *args], stderr=subprocess.STDOUT)


def ui():
    adb("shell", "uiautomator", "dump", "/sdcard/claudelink-ui.xml")
    return ET.fromstring(adb("shell", "cat", "/sdcard/claudelink-ui.xml"))


def center(node):
    x1, y1, x2, y2 = map(int, re.findall(r"\d+", node.get("bounds")))
    return str((x1 + x2) // 2), str((y1 + y2) // 2)


def tap(label):
    nodes = [n for n in ui().iter("node") if n.get("text") == label]
    if not nodes:
        raise AssertionError("Missing UI label: " + label)
    adb("shell", "input", "tap", *center(nodes[0]))
    print("Tapped:", label, flush=True)


def write(index, value):
    assert re.fullmatch(r"[A-Za-z0-9:/._-]+", value), "Only test fixture ASCII is accepted"
    nodes = [n for n in ui().iter("node") if n.get("class") == "android.widget.EditText"]
    adb("shell", "input", "tap", *center(nodes[index]))
    adb("shell", "input", "keycombination", "113", "29")
    adb("shell", "input", "keyevent", "67")
    adb("shell", "input", "text", value)
    print("Filled test field", index, flush=True)


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    command = sys.argv[1]
    if command == "dump":
        for node in ui().iter("node"):
            if node.get("text"):
                print(node.get("class").split(".")[-1], repr(node.get("text")), node.get("bounds"), node.get("enabled"))
    elif command == "tap":
        tap(sys.argv[2])
    elif command == "write":
        write(int(sys.argv[2]), sys.argv[3])
    elif command == "long-contains":
        nodes = [n for n in ui().iter("node") if sys.argv[2] in n.get("text", "") and n.get("class") == "android.widget.Button"]
        assert len(nodes) == 1, "Expected one visible test node"
        point = center(nodes[0])
        adb("shell", "input", "swipe", *point, *point, "800")
    elif command == "add-subscription":
        tap("订阅")
        tap("添加订阅")
        write(0, "LocalDemo")
        write(1, "http://10.0.2.2:18787/sub")
        adb("shell", "input", "keyevent", "4")
        tap("保存")
        tap("更新订阅")
