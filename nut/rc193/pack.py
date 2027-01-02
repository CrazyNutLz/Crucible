from pathlib import Path
import json,os,hashlib,zipfile,runpy,shutil,re,sys
J=Path.cwd().parent;DEV=J.parents[2]
assert __debug__ and J.parent==Path(r'G:\codexProject\isolation\CN') and re.fullmatch(r'C193-B3-[0-9a-f]{10}',J.name)
assert all(Path(os.environ[k])==J/'tmp' for k in ('TMP','TEMP','TMPDIR'))
def checked(f):
    assert f.resolve(strict=True)==f and not any(x.lstat().st_file_attributes&1024 for x in (f,*f.parents))
    return f
def sha(f):return hashlib.sha256(checked(f).read_bytes()).hexdigest()
s=checked(J/'out/server')
chat=checked(DEV/'PrivateChatName/release/1.0.0')
kit=checked(DEV/'293待更新/服务端交付/2.9.3-rc.2/入口联调')
prev=checked(DEV/'isolation/NutServerManager/N20270101-224839-293ccaa1ef/server')
manifest=json.loads((s/'manifest.json').read_bytes())
for k,h in manifest['add'].items():assert sha(s/k)==h
oldname,=manifest['move_out']
checker=chat/'check_nut181rc1.py'
assert sha(checker)=='5178e6d4e4a896a8f19932ed31542d1adafd6ab774c533e1f009717fad38aa3c'
old=runpy.run_path(str(checker))
files={oldname:prev/oldname,checker.name:checker, 'nut-293.reviewed':chat/'nut-293.reviewed'}
for k in ('CORE','BATCH','ARGS'):files[old[k]]=kit/old[k]
for k,f in files.items():
    if k==checker.name:continue
    assert sha(f)==(manifest['move_out'][k] if k==oldname else old['ARG_HASH'] if k==old['ARGS'] else old['REQUIRED'][k])
def pack(name,items):
    path=s/name
    with zipfile.ZipFile(path,'x',compression=zipfile.ZIP_DEFLATED) as z:
        for k,v in sorted(items.items()):
            info=zipfile.ZipInfo(k)
            info.compress_type=zipfile.ZIP_DEFLATED
            z.writestr(info,checked(v).read_bytes())
    with zipfile.ZipFile(path) as z:
        assert z.testzip() is None and sorted(z.namelist())==sorted(items)
        for k,v in items.items():assert sha(v)==hashlib.sha256(z.read(k)).hexdigest()
pack('rollback-181rc1-bridge2.zip',files)
pack('Nut-193rc3-Bridge3.zip',{k:s/k for k in [*manifest['add'],'manifest.json','README.md']})
src=s/'复建'
src.mkdir()
for f in ('build.py','runtime.py','test.py','pack.py'):shutil.copyfile(checked(Path.cwd()/f),src/f)
proof=checked(J/'out/test.log').read_text('utf8')
assert proof.count('negative cases & clean recheck OK')==2
(s/'验证结果.txt').write_bytes(proof.encode('utf8'))
pins={p.relative_to(s).as_posix():sha(p) for p in sorted(s.rglob('*')) if p.is_file()}
(s/'SHA256SUMS.txt').write_bytes(''.join(h+'  '+k+'\n' for k,h in pins.items()).encode('utf8'))
print(len(pins),sha(s/'Nut-193rc3-Bridge3.zip'),sha(s/'SHA256SUMS.txt'))