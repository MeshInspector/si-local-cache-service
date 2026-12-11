import os
import sys

base_path = os.path.dirname(os.path.abspath(__file__))

wix_path = r"..\..\installers\windows\LocalCacheServiceInstaller"


def write_version_info(base_path, wix_path):
    si_path = os.path.join(base_path, wix_path)

    version = str(sys.argv[1])
    version = "".join(
        c for c in version if c.isalnum() or c.count(".") > 0
    )

    print(version)
    version_file_path = os.path.join(str(si_path), "Version.wxi")
    with open(version_file_path, "w") as version_file:
        version_file.write('<?xml version="1.0" encoding="utf-8"?>\n')
        version_file.write(" <Include>\n")
        version_file.write(f'   <?define ProductVersion="{version}" ?>\n')
        version_file.write(" </Include>\n")


write_version_info(base_path, wix_path)
