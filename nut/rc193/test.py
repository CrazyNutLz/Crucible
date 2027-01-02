"""Offline fixture. Never launch BAT, Java or a synchronizer or read a live instance."""
from pathlib import Path
import sys,os,shutil,zipfile,subprocess,json,hashlib,uuid,gzip,ast,re,time,contextlib,io
J=Path.cwd().parent
DEV=J.parents[2]
assert __debug__ and J.parent==Path(r'G:\codexProject\isolation\CN') and re.fullmatch(r'C193-B3-[0-9a-f]{10}',J.name)
assert all(Path(os.environ[k])==J/'tmp' for k in ('TMP','TEMP','TMPDIR'))
def clean(p):
    assert p.resolve(strict=True)==p and not any(q.lstat().st_file_attributes&1024 for q in [p,*p.parents])
    return p
clean(J)
built=clean(J/'out/server')
root=J/'build/fixture'
ref=clean(DEV/'isolation/NutServerManager/N20270101-224839-293ccaa1ef/server')
kit=clean(DEV/'293待更新/服务端交付/2.9.3-rc.2')
old=clean(DEV/'PrivateChatName/release/1.0.0')
def sha(path):
    with clean(path).open('rb') as f:return hashlib.file_digest(f,'sha256').hexdigest()
def install(p,d):
    assert d.is_relative_to(root) and not d.is_symlink()
    d.parent.mkdir(parents=True,exist_ok=True)
    clean(d.parent);clean(p)
    if d.exists():assert clean(d).stat().st_nlink==1
    shutil.copyfile(p,d)
def overlay(p):
    for f in clean(p).rglob('*'):
        if f.is_file():install(f,root/f.relative_to(p))
def archive(path,items):
    assert path.is_relative_to(root)
    clean(path.parent)
    with zipfile.ZipFile(path,'w') as z:
        for k,v in items.items():z.writestr(k,v)
def catalog(paths):
    files=sorted((p.relative_to(root).as_posix().casefold(),sha(p)) for p in paths)
    return len(files),hashlib.sha256(''.join(k+'\0'+h+'\n' for k,h in files).encode()).hexdigest()
root.mkdir(exist_ok=True)
overlay(built/'common')
manifest=json.loads((built/'manifest.json').read_bytes())
bridge,=(root/'mods').glob('*.jar')
previous,=manifest['move_out'].keys()
assert sha(ref/previous)==manifest['move_out'][previous]
check='check_nut193rc3.py'
args='nut-193rc3.jvmargs'
def offline(want=True):
    p=subprocess.run([sys.executable,'-B','-I','-S','-X','utf8',check,'--package'],cwd=root,capture_output=True)
    assert (p.returncode==0)==want,(p.stdout[-140:],p.stderr[-140:])
for mode in ('auto','recover'):
    overlay(built/mode)
    offline()
    install(ref/previous,bridge)
    offline(False)
    install(built/'common/mods'/bridge.name,bridge)
    install(old/'nut-293.reviewed',root/'nut-293.reviewed')
    offline(False)
    install(built/'common/nut-293.reviewed',root/'nut-293.reviewed')
    install(built/('recover' if mode=='auto' else 'auto')/args,root/args)
    offline(False)
    overlay(built/mode)
    print(mode,'package + wrong bridge / review / mixed args OK')
# Exact reviewed development mods and libraries, no live files.
baseline=json.loads((kit/'manifest.json').read_bytes())
for key,expected in baseline['mods'].items():
    if 'mods/'+key==previous:continue
    source=ref/'mods'/key
    assert sha(source)==expected,key
    install(source,root/'mods'/key)
for f in (ref/'libraries').rglob('*.jar'):install(f,root/f.relative_to(ref))
for group in ('mods','libraries'):
    n,h=catalog((root/group).rglob('*.jar'))
    assert f'{group} {n} {h}' in manifest['delivery_only']
    print('reviewed',group,n,h[:12])
for f in (kit/'入口联调/plugins').glob('*.jar'):install(f,root/'plugins'/f.name)
chat=old/'PrivateChatName-1.0.0.jar'
install(chat,root/'plugins'/chat.name)
for k in ('lwjgl3ify-forgePatches.jar','crucible-java9args.txt'):install(ref/k,root/k)
install(kit/'入口联调/config/spark/config.json',root/'config/spark/config.json')
os.chdir(root)
(root/'World/betterquesting').mkdir(parents=True)
(root/'World/level.dat').write_bytes(b'isolated existence fixture')
(root/'server.properties').write_text('level-name=World\n',encoding='ascii')
(root/'config/betterquesting').mkdir(parents=True)
source=(built/'auto'/check).read_text('utf8')
ids=ast.literal_eval(re.search(r'^    ids=(\{.*\})$',source,re.M)[1])
def row(k,t):
    x=uuid.UUID(k).int
    return {t+'ID'+side+':4':int.from_bytes(((x>>shift)&(2**64-1)).to_bytes(8,'big'),'big',signed=True)
            for side,shift in [('High',64),('Low',0)]}
quests={'questDatabase:9':{k:row(k,'quest') for k in ids},
        'questLines:9':{str(i):dict(row(str(uuid.UUID(int=i)),'questLine'),**{'quests:9':{k:row(k,'quest') for k,v in ids.items() if v==i}}) for i in (1,2)},
        'questSettings:10':{'betterquesting:10':{'pack_version:3':2207}}}
db=json.dumps(quests).encode()
(root/'config/betterquesting/DefaultQuests.json.gz').write_bytes(gzip.compress(db))
q=root/'World/betterquesting/QuestDatabase.json'
q.write_bytes(db)
# Exercise the actual main() including check and run. Only the site identity,
# auth agent, synchronizer and private BAT template are synthetic.
lines=['offline']*52
lines[35]='  -javaagent:nide8auth.jar=offline ^'
(root/'startserver.bat').write_text('\n'.join(lines),encoding='utf8')
lines[35]='[[AUTH]]'
fake_sha=hashlib.sha256('\n'.join(lines).encode()).hexdigest()
for k in ('nide8auth.jar','fixture-sync.py'):(root/k).write_bytes(b'not executable')
os.environ.update(SERVER_JAR=manifest['core'],NUT_RC_AGENT='-javaagent:nide8auth.jar=offline',
    JAVA_PATH=re.search('set "JAVA_PATH=([^"]+)"',(root/'startserver-nut-193rc3.bat').read_text())[1])
sys.argv=[check]
def load(mode):
    overlay(built/mode)
    src=(root/check).read_text('utf8')
    assert sha(root/check)==manifest['add'][mode+'/'+check]
    needle='7ef0db995b7acc777436ccfe95094e7aafcc136892fae32e6d5f87bb6089f67c'
    assert src.count(needle)==1
    c=dict(__file__=str(root/check),__name__='fixture')
    exec(compile(src.replace(needle,fake_sha),check,'exec'),c)
    c['INSTANCE']=root
    required=c['REQUIRED']
    ext,=[k for k in required if Path(k).is_absolute()]
    assert ext.endswith('sync_worlds.py')
    del required[ext]
    for k in ('nide8auth.jar','fixture-sync.py'):required[k]=sha(root/k)
    return c
def run(want='',command='check'):
    os.environ['NUT_RC_MODE']=command
    out=io.StringIO()
    try:
        with contextlib.redirect_stderr(out),contextlib.redirect_stdout(out):c['main']()
    except SystemExit as e:
        assert e.code!=0 and want and want.lower() in out.getvalue().lower(),out.getvalue()[-240:]
        return
    assert not want,want
    assert 'File checks passed' in out.getvalue()
def move(a,b):
    assert a.is_relative_to(root) and b.is_relative_to(root) and not b.exists()
    clean(a);clean(b.parent);a.rename(b)
def withdraw(p):
    assert p.is_relative_to(root) and clean(p).stat().st_nlink==1
    p.unlink()

review=root/'nut-293.reviewed'
chatfile=root/'plugins'/chat.name
backup,=(root/'plugins').glob('*eBackup*.jar')
su,=(root/'mods').glob('ServerUtilities-*.jar')
for mode in ('auto','recover'):
    c=load(mode)
    pins=[review,root/args,root/check,root/c['BATCH'],root/manifest['core'],bridge,backup]
    pinned=list(map(sha,pins))
    assert not (root/'nut-293.removed').exists()
    t=time.monotonic()
    run()
    print(mode,'runtime baseline OK',round((time.monotonic()-t)*1000),'ms',flush=True)
    # Keep the selector and approved files unchanged throughout edits.
    mod=root/'mods/GTNut-Helper.jar'
    plugin=root/'plugins/sparkle.jar'
    archive(mod,{'foo/Mod.class':'v1'})
    archive(plugin,{'plugin.yml':'name: Sparkle\nmain: org.sparkle.Test\n'})
    run(command='run')
    archive(mod,{'foo/Mod.class':'v2'})
    archive(plugin,{'plugin.yml':'name: spark-utilities\nmain: org.tools.Helper\n'})
    newchat=root/'plugins/Chat-local-2.jar'
    move(chatfile,newchat)
    run()
    archive(newchat,{'plugin.yml':'name: PrivateChatName\nversion: 2\nmain: org.local.Chat\n'})
    run(command='run')
    withdraw(newchat);withdraw(mod);withdraw(plugin)
    run()
    install(chat,chatfile)
    assert list(map(sha,pins))==pinned
    print(mode,'ordinary add/replace/rename/remove, chat change, absent receipt, unchanged pins OK',flush=True)
    install(ref/previous,bridge)
    run('key component: NutBridge')
    install(built/'common/mods'/bridge.name,bridge)
    install(old/'nut-293.reviewed',review)
    run('file identity mismatch')
    install(built/'common/nut-293.reviewed',review)
    for item,reason in [(ref/previous,'NutBridge'),(backup,'eBackup'),(su,'ServerUtilities'),(ref/'mods/Nut293Lab.jar','test probe')]:
        extra=root/('plugins' if item==backup else 'mods')/'renamed-extra.jar'
        install(item,extra)
        run(reason)
        withdraw(extra)
    archive(plugin,{'plugin.yml':'name: "spark" # actual id\nmain: me.lucko.spark.bukkit.BukkitSparkPlugin\n'})
    run('Bukkit spark');withdraw(plugin)
    archive(plugin,{'plugin.yml':"name: 'spark'\nmain: other.Implementation\n"})
    run('Bukkit spark');withdraw(plugin)
    archive(root/'libraries/unapproved.jar',{})
    run('runtime libraries');withdraw(root/'libraries/unapproved.jar')
    spark=root/'config/spark/config.json'
    original=spark.read_bytes()
    spark.write_bytes(b'{"backgroundProfiler":true}')
    run('backgroundProfiler');spark.write_bytes(original)
    q.write_bytes(db.replace(next(iter(ids)).encode(),b'new'))
    changed=json.loads(db)
    del changed['questDatabase:9'][next(iter(ids))]
    q.write_text(json.dumps(changed))
    run('Missing server');q.write_bytes(db)
    props=root/'server.properties'
    props.write_bytes(b'level-name=wrong\n')
    run('level-name');props.write_bytes(b'level-name=World\n')
    install(built/('recover' if mode=='auto' else 'auto')/args,root/args)
    run('Unreviewed RC JVM')
    install(built/mode/args,root/args)
    assert list(map(sha,pins))==pinned
    run(command='run')
    print(mode,'negative cases & clean recheck OK',flush=True)