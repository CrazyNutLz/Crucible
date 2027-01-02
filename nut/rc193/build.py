"""Build both RC.3 launch profiles from the approved 1ae5f67 output of entry.py."""
import sys, os, json, hashlib, re, pprint, shutil, runpy
from pathlib import Path

# One reviewed change point for a compatible bridge. Never learn hashes from a server.
BRIDGE = ('NutBridge-0.4.0-rc.3.jar',
          'a2b2da4801a33ba5375a2b1c0824952b0947cb190a235d8e8ea0ffdc2574068e',
          'f8c3589a92d3dce1385acf8967232d1891dd063cb30f4ca725eb290beccbf0da')
BASE = Path(__file__).resolve().parent
J = Path.cwd().parent
DEV = J.parents[2]
assert __debug__ and J.parent == Path(r'G:\codexProject\isolation\CN') and re.fullmatch(r'C193-B3-[a-f0-9]{10}',J.name)
assert Path.cwd()==J/'work' and all(Path(os.environ[k])==J/'tmp' for k in ('TMP','TEMP','TMPDIR'))
def clean(p):
    assert p.resolve(strict=True)==p and not any(q.lstat().st_file_attributes&1024 for q in (p,*p.parents))
    return p
def sha(p):
    with clean(p).open('rb') as stream:return hashlib.file_digest(stream,'sha256').hexdigest()
def copy(p,q):
    clean(p); clean(q.parent)
    assert not os.path.lexists(q)
    shutil.copyfile(p,q)
def catalog(items):
    assert len(items)==len({k for k,v in items})
    return hashlib.sha256(''.join(k+'\0'+v+'\n' for k,v in sorted(items)).encode()).hexdigest()
def summary(mods):
    return catalog([('mods/'+k.casefold(),v) for k,v in mods.items()])

old=clean(DEV/'Nut-Joint-Lifecycle/待更新/1.9.0-rc.3-auto')
kit=clean(DEV/'293待更新/服务端交付/2.9.3-rc.2')
chat=clean(DEV/'PrivateChatName/release/1.0.0')
supplier=clean(Path(sys.argv[1]))
assert supplier.is_relative_to(DEV)
assert sha(old/'SHA256SUMS.txt')=='f92e093d003d8d83e5bb9c749655fd286fff08ebae0818ac6945d222359f1596'
for row in (old/'SHA256SUMS.txt').read_text('utf8').splitlines():
    h,k=row.split('  ',1)
    assert sha(old/k)==h
assert sha(kit/'manifest.json')=='93910f27ae852f04c9d8a9f5d6cd8495fd26064074fd33bf364165f09140a36e'
m=json.loads((kit/'manifest.json').read_bytes())
name,bridge_hash,review_hash=BRIDGE
bridge=supplier/'mods'/name
review=supplier/'nut-293.reviewed'
assert sha(bridge)==bridge_hash and sha(review)==review_hash
assert sha(chat/'nut-293.reviewed')=='81aa4a3dd3c0d90cb77e12fc036a6596d0c76d2f99af0064153c227a7cfad742'
assert sha(chat/'plugins48-chat.txt')=='a0241872a1706a751151feb387b0b3fc509ce0f3f3e777ffa1e744617427c7bc'
plugins=[(k,v) for v,k in (x.split(' ',1) for x in (chat/'plugins48-chat.txt').read_text('utf8').splitlines())]
old_lines=(chat/'nut-293.reviewed').read_text('utf8').splitlines()
assert old_lines[1]==f"mods 229 {summary(m['mods'])}" and old_lines[2]==f"plugins 48 {catalog(plugins)}"
assert len(plugins)==48 and len(m['mods'])==229
before,=[k for k in m['mods'] if k.casefold().startswith('nutbridge-')]
newmods=dict(m['mods'])
removed=newmods.pop(before)
assert name not in newmods
newmods[name]=bridge_hash
assert review.read_text('utf8').splitlines()==[old_lines[0],f'mods 229 {summary(newmods)}',*old_lines[2:]]
expected={'mods/'+k.casefold():v for k,v in newmods.items()}
expected.update(plugins)
ids={
 'NutBridge':'nut/bridge/NutBridge.class',
 'eBackup':'dev/espi/ebackup/eBackup.class',
 'ServerUtilities':'serverutils/ServerUtilities.class',
 'personalspace':'me/eigenraven/personalspace/world/PersonalWorldProvider.class',
 'Railcraft':'mods/railcraft/common/blocks/machine/alpha/TileAnchorWorld.class',
 'hodgepodge':'com/mitchej123/hodgepodge/util/WorldDataSaver.class',
 'BetterQuesting':'betterquesting/core/BetterQuesting.class',
 'lwjgl3ify':'me/eigenraven/lwjgl3ify/core/Lwjgl3ifyCoremod.class',
 '+unimixins-all':'io/github/legacymoddingmc/unimixins/all/AllCore.class',
 'sparkNH':'me/lucko/spark/forge/Forge1710SparkMod.class',
 'GTNut':'io/github/crazynutlz/gtnut/GTNutMod.class',
 'AENut':'io/github/crazynutlz/aenut/AENutMod.class',
 'PDP':'local/pdp/Plugin.class',
}
direct={}
for component in ids.keys()-{'GTNut','AENut','PDP','sparkNH'}:
    key,=[k for k in expected if re.sub(r'^\[[^\]]+\]','',Path(k).name).startswith(component.lower()+'-')]
    direct[component]=(key,expected[key])
assert direct['NutBridge']==('mods/'+name.lower(),bridge_hash)
rt=clean(BASE/'runtime.py').read_text('utf8')
out=J/'out'/'server'
assert not os.path.lexists(out)
clean(out.parent)
common=out/'common'
(common/'mods').mkdir(parents=True)
copy(bridge,common/'mods'/name)
copy(review,common/review.name)
code='check_nut193rc3.py'
bat='startserver-nut-193rc3.bat'
args='nut-193rc3.jvmargs'
for mode in ('auto','recover'):
    prefix=old/mode
    source=prefix/code
    cfg=runpy.run_path(str(source),run_name='approved_entry')
    core=cfg['CORE']
    if mode=='auto':copy(old/'auto'/core,common/core)
    path=out/mode
    path.mkdir()
    copy(prefix/bat,path/bat)
    copy(prefix/args,path/args)
    s=source.read_text('utf8')
    def replace(start,end,payload):
        global s
        a=s.index(start);b=s.index(end,a)
        s=s[:a]+payload+'\n\n'+s[b:]
    # No references to unrelated retired builds on the new launch path.
    required={k:v for k,v in cfg['REQUIRED'].items() if k==core or not k.startswith(('Crucible-','startserver-nut-18'))}
    required[review.name]=review_hash
    replace('REQUIRED =','def need(', 'REQUIRED = '+pprint.pformat(required))
    replace('CATALOG =','NUT18 =','\n'.join(k+' = '+pprint.pformat(v) for k,v in
       [('BRIDGE_NAME',name),('DIRECT',direct),('IDENTITIES',ids),('LIB_HASH',old_lines[3].split()[2])]))
    replace('def package():','def strict_json(',rt)
    replace("    if sys.argv[1:] == ['--inventory']:",'    need(not sys.argv[1:]', '')
    s=s.replace('    compare_catalog()','    world()\n    libraries()\n    components()').replace('[Nut18]','[Nut19]')
    assert s.count('    components()')==1 and all(t not in s for t in ['nut-293.removed','PrivateChatName','verify_transition','compare_catalog','rc.2.jar','catalog()'])
    (path/code).write_bytes(s.encode())
    compile(s,code,'exec')
def listing():
    return {f.relative_to(out).as_posix():sha(f) for f in sorted(out.rglob('*')) if f.is_file()}
manifest={'core':core,'add':listing(),'move_out':{'mods/'+before:removed},
          'preserve':['nut-293.removed','181rc1','NSM Data'],
          'replace':{'nut-293.reviewed':sha(chat/'nut-293.reviewed')},
          'delivery_only':review.read_text('utf8').splitlines()[1:],
          'active':'auto','recovery':'recover'}
(out/'manifest.json').write_text(json.dumps(manifest,indent=2,ensure_ascii=False)+'\n',encoding='utf8')
print('RC.3 common + auto / recover ready',sha(common/core)[:12],name,review_hash[:12])