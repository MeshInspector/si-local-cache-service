import json
import os
import re
import sys

base_path = os.path.dirname(os.path.abspath(__file__))

wix_path = r"..\..\installers\windows\LocalCacheServiceInstaller"

environments = {
    "prod": {
        "service_id": "SmileInspectorCache",
        "service_name": "SmileInspector Cache Service",
        "package_name": "SmileInspector LCS Service",
        "root_folder": "SmileInspector",
        "upgrade_code": "5791F7A8-3980-459E-A6F7-69EE0E739A9F",
    },
    "qa": {
        "service_id": "SmileInspectorCacheQA",
        "service_name": "SmileInspector Cache Service (QA)",
        "package_name": "SmileInspector LCS Service (QA)",
        "root_folder": "SmileInspectorQa",
        "upgrade_code": "8FDCD7C3-4708-462D-805B-80DA0A777626",
    },
    "dev": {
        "service_id": "SmileInspectorCacheDev",
        "service_name": "SmileInspector Cache Service (DEV)",
        "package_name": "SmileInspector LCS Service (DEV)",
        "root_folder": "SmileInspectorDev",
        "upgrade_code": "DDE7E862-B012-4EEE-B9EE-BC5F9BDC0FA8",
    },
}


def replace_tag(text, tag, value):
    open_tag = "<" + tag + ">"
    close_tag = "</" + tag + ">"

    start = text.index(open_tag)
    end = text.index(close_tag)

    return text[:start] + open_tag + value + text[end:]


def write_service_config(base_path, settings):
    config_file_path = os.path.join(base_path, "lcs-service.xml")

    with open(
        config_file_path, "r", encoding="utf-8", newline=""
    ) as config_file:
        config = config_file.read()

    root_path = "\\".join([r"%ProgramData%", settings["root_folder"]])
    log_path = "\\".join([root_path, "logs"])
    data_path = "\\".join([root_path, "data"])
    case_folders_path = "\\".join([root_path, "cases"])

    config = replace_tag(config, "id", settings["service_id"])
    config = replace_tag(config, "name", settings["service_name"])
    config = replace_tag(config, "logpath", log_path)
    config = re.sub(
        r'(<env name="LCS_DATA_DIR" value=")[^"]*(")',
        lambda m: m.group(1) + data_path + m.group(2),
        config,
    )
    config = re.sub(
        r'(<env name="LCS_CASE_FOLDERS_DIR" value=")[^"]*(")',
        lambda m: m.group(1) + case_folders_path + m.group(2),
        config,
    )

    with open(
        config_file_path, "w", encoding="utf-8", newline=""
    ) as config_file:
        config_file.write(config)


def write_environment_info(base_path, wix_path, settings):
    si_path = os.path.join(base_path, wix_path)

    environment_file_path = os.path.join(str(si_path), "Environment.wxi")
    with open(environment_file_path, "w") as environment_file:
        environment_file.write('<?xml version="1.0" encoding="utf-8"?>\n')
        environment_file.write(" <Include>\n")
        environment_file.write(
            f'   <?define Name="{settings["package_name"]}" ?>\n'
        )
        environment_file.write(
            f'   <?define ServiceId="{settings["service_id"]}" ?>\n'
        )
        environment_file.write(
            f'   <?define UpgradeCode="{settings["upgrade_code"]}" ?>\n'
        )
        environment_file.write(
            f'   <?define RootFolder="{settings["root_folder"]}" ?>\n'
        )
        environment_file.write(" </Include>\n")


extra_environments_file = os.environ.get("LCS_ENVIRONMENTS_FILE")
if extra_environments_file:
    with open(extra_environments_file, encoding="utf-8") as file:
        environments.update(json.load(file))

environment = str(sys.argv[1]).lower() if len(sys.argv) > 1 else "prod"

if environment not in environments:
    print(
        f"Unknown environment '{environment}'. "
        f"Expected one of: {', '.join(environments)}"
    )
    sys.exit(1)

settings = environments[environment]
print(
    f"{environment} -> service id: {settings['service_id']}, "
    f"display name: {settings['service_name']}"
)

write_service_config(base_path, settings)
write_environment_info(base_path, wix_path, settings)
