import os
import sys
import shutil
from pathlib import Path
from pathlib import PureWindowsPath

base_path = os.path.dirname(os.path.abspath(__file__))
base_path = os.path.join(base_path,"..\\..")

installer_home = "installers\\windows\\LocalCacheServiceInstaller\\LocalCacheServiceInstaller.sln"
target = ''

if len(sys.argv) > 1:
    installer_home = sys.argv[1]
if len(sys.argv) > 2:
    target = sys.argv[2]

vs_path_2022 = 'C:\\Program Files\\Microsoft Visual Studio\\2022\\Community\\MSBuild\\Current\\Bin\\MSBuild.exe'

if os.path.exists(vs_path_2022):
    if len(target) > 1:
        build_cmd = f'"{vs_path_2022}" {installer_home} /target:{target} -m -p:Configuration=Release -p:Platform=x64 -Restore'
    else:
        build_cmd = f'"{vs_path_2022}" {installer_home} -m -p:Configuration=Release -p:Platform=x64 -Restore'        
else:
    print("Visual Studio 2022 not found. Please make sure either version is installed.")
    sys.exit(1)

print(build_cmd)
res = os.system(build_cmd)


sys.exit(res)
