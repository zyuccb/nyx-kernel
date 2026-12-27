#!/usr/bin/env python3
"""Static safety/structure checks for the chopin 4.19 AnyKernel3 flashable zip.

Usage: check-package.py <Nyx-Chopin-4.19-*.zip>

This does not prove the image boots.  It verifies the package contains the
expected root boot-image payload (Image.gz + dtb), the vendor_v3_setup marker
that stops AnyKernel3's automatic vendor_boot branch from moving the DTB away,
Android 13 / chopin properties, and no vendor modules or unrelated images.
"""

import re
import sys
import zipfile


REQUIRED = [
    "anykernel.sh",
    "Image.gz",
    "dtb",
    "vendor_v3_setup",
    "META-INF/com/google/android/update-binary",
    "META-INF/com/google/android/updater-script",
    "tools/ak3-core.sh",
    "tools/magiskboot",
    "tools/busybox",
]

FORBIDDEN_SUFFIX = (".ko", ".img", ".apk")
FORBIDDEN_BASENAME_PREFIX = ("vendor_boot", "dtbo", "vbmeta", "vendor_ramdisk",
                             "vendor_patch", "vendor_kernel_boot", "init_boot")


def fail(msg):
    print("FAIL: " + msg, file=sys.stderr)
    return False


def main():
    if len(sys.argv) != 2:
        print(__doc__, file=sys.stderr)
        return 2
    path = sys.argv[1]
    errors = []
    with zipfile.ZipFile(path) as zf:
        infos = {i.filename: i for i in zf.infolist()}
        names = set(infos)

        for req in REQUIRED:
            if req not in names:
                errors.append(fail("missing required entry: {req}"))

        if "vendor_v3_setup" in names and infos["vendor_v3_setup"].file_size != 0:
            errors.append(fail("vendor_v3_setup must be empty"))
        if "Image.gz" in names:
            if infos["Image.gz"].file_size < 1_000_000:
                errors.append(fail("Image.gz is unexpectedly small"))
            with zf.open("Image.gz") as f:
                if f.read(2) != b"\x1f\x8b":
                    errors.append(fail("Image.gz is not gzip"))
        if "dtb" in names:
            with zf.open("dtb") as f:
                if f.read(4) != b"\xd0\x0d\xfe\xed":
                    errors.append(fail("dtb is not a flattened device tree"))

        if "anykernel.sh" in names:
            text = zf.read("anykernel.sh").decode("utf-8", "replace")
            checks = {
                "properties() { '": "properties block missing",
                "device.name1=chopin": "chopin device check missing",
                "supported.versions=13": "Android 13 support property missing",
                "do.devicecheck=1": "device check disabled",
                "do.modules=0": "modules should be disabled",
                "BLOCK=boot;": "BLOCK must be boot",
                "IS_SLOT_DEVICE=auto;": "slot autodetection missing",
                "PATCH_VBMETA_FLAG=auto;": "vbmeta patch policy missing",
                "split_boot;": "split_boot call missing",
                "flash_boot;": "flash_boot call missing",
            }
            for needle, msg in checks.items():
                if needle not in text:
                    errors.append(fail("anykernel.sh: " + msg))
            if "write_boot" in text:
                errors.append(fail("anykernel.sh must not call write_boot"))
            if not re.search(r"(?m)^supported\.versions=13\r?$", text):
                errors.append(fail("anykernel.sh supported.versions is not exactly 13"))

        for name, info in infos.items():
            if name.endswith("/"):
                continue  # directory entry
            base = name.rsplit("/", 1)[-1]
            if ".git" in name.split("/"):
                errors.append(fail("git metadata inside package: " + name))
            if name.endswith(FORBIDDEN_SUFFIX):
                errors.append(fail("forbidden binary/image in package: " + name))
            if base.startswith(FORBIDDEN_BASENAME_PREFIX):
                errors.append(fail("forbidden boot-chain component: " + name))
            if name.startswith("modules/") and info.file_size:
                errors.append(fail("vendor module included: " + name))

        bad = zf.testzip()
        if bad is not None:
            errors.append(fail("corrupt zip entry: " + bad))

    if errors:
        print("package checks failed (%d)" % len(errors), file=sys.stderr)
        return 1
    print("package checks passed: %s" % path)
    return 0


if __name__ == "__main__":
    sys.exit(main())
