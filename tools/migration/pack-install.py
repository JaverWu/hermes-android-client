from pathlib import Path
import shutil,hashlib,sys
base=Path(__file__).resolve().parent
target=Path(sys.argv[1])
target.mkdir(exist_ok=True,parents=True)
stage=target/'迁移组件/transfer.apk'
stage.parent.mkdir(exist_ok=True)
release=target/'Hermes-2.2.1.apk'
shutil.copyfile(base/'staging/local-transfer.apk',stage)
stage29=target/'迁移组件/transfer-api29.apk'
shutil.copyfile(base/'staging/compat-transfer.apk',stage29)
shutil.copyfile(sys.argv[2],release)
def sha(p):
    return hashlib.sha256(p.read_bytes()).hexdigest()
script=(base/'installer.template').read_text().replace('__RELEASE__',sha(release)).replace('__STAGE__',sha(stage)).replace('__STAGE29__',sha(stage29)).replace('__TRANSFER__',(base/'migrate-device.sh').read_text().strip())
if len(sys.argv)>3:
    assert sys.argv[3].startswith("emulator-") and sys.argv[3][9:].isdigit()
    script=script.replace('adb -d "', 'adb -s '+sys.argv[3]+' "')
out=target/'安装并迁移.command'
out.write_text(script)
out.chmod(0o755)
