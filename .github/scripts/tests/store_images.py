"""Image dimensions for store listing tests."""
import re
import shutil
import subprocess


def dimensions(image):
    # macOS CI has sips. Use ImageMagick on Linux.
    if shutil.which("sips"):
        output = subprocess.check_output(
            ["sips", "-g", "pixelWidth", "-g", "pixelHeight", str(image)], text=True
        )
        values = dict(re.findall(r"pixel(Width|Height): (\d+)", output))
        return int(values["Width"]), int(values["Height"])
    output = subprocess.check_output(["identify", "-format", "%w %h", str(image)], text=True)
    return tuple(map(int, output.split()))
