# Common runtime checks. Only active loader roots and explicit dependencies.
import zipfile

def digest(path):
    with local(path).open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()

def directory(path):
    info = path.lstat()
    need(stat.S_ISDIR(info.st_mode) and not info.st_file_attributes & 1024
         and path.resolve(strict=True) == path, 'Unsafe directory: ' + path.name)
    return path

def libraries():
    # JVM libraries remain a closed runtime. Do not traverse mods or plugins here.
    pending, files = [ROOT / 'libraries'], {}
    while pending:
        for item in directory(pending.pop()).iterdir():
            need(not item.lstat().st_file_attributes & 1024, 'Redirected runtime library.')
            if item.is_dir():
                pending.append(item)
            elif item.suffix.casefold() == '.jar':
                key = item.relative_to(ROOT).as_posix().casefold()
                need(key not in files, 'Duplicate library path.')
                files[key] = digest(item)
    signature = ''.join(k+'\0'+files[k]+'\n' for k in sorted(files))
    need(hashlib.sha256(signature.encode()).hexdigest() == LIB_HASH, 'Unreviewed runtime libraries.')

PROBE = re.compile(r'(?:dimensionmatrixprobe|candidateprobe|compatibilityprobe|inventoryprobe|'
                   r'embeddedprobe|nsmprobe|componentproof|nut293lab|offline193|offline1462)(?:[-_.]\d.*)?',re.I)
PROBE_CLASSES = {'local/n293/Probe293.class','lab193/Trial.class','lab1462/Load1462.class'}

def active_jars():
    for base in (ROOT/'mods', ROOT/'mods/1.7.10', ROOT/'plugins'):
        if base.name=='1.7.10' and not os.path.lexists(base):
            continue
        for item in directory(base).iterdir():
            if item.suffix.casefold() in (('.jar',) if base.name=='plugins' else ('.jar','.zip')):
                yield local(item)

def components():
    # Check specific classes, not filename prefixes. Never execute or extract a JAR.
    # Looking only at basenames would miss renamed duplicates and misidentify addons.
    found = {}
    for path in active_jars():
        need(not PROBE.fullmatch(path.stem), 'Remove test probe: '+path.name)
        key = path.relative_to(ROOT).as_posix().casefold()
        try:
            with zipfile.ZipFile(path) as jar:
                names = jar.NameToInfo
                need(PROBE_CLASSES.isdisjoint(names), 'Remove test probe: '+path.name)
                if path.parent.name=='plugins' and 'plugin.yml' in names:
                    info = jar.getinfo('plugin.yml')
                    need(info.file_size<=1048576, 'Oversized plugin description: '+path.name)
                    desc = jar.read(info).decode('utf-8-sig',errors='replace')
                    spark = re.search(r"""(?im)^[ \t]*['"]?(?:name['"]?\s*:\s*['"]?spark['"]?\s*(?:#.*)?$|main['"]?\s*:\s*['"]?me\.lucko\.spark\.bukkit\.)""",desc)
                    need(not spark and 'me/lucko/spark/bukkit/BukkitSparkPlugin.class' not in names,
                         'Remove Bukkit spark, keep Forge sparkNH.')
                for component, marker in IDENTITIES.items():
                    if marker not in names:
                        continue
                    need(component not in found, 'Duplicate component: '+component)
                    found[component] = key
        except zipfile.BadZipFile:
            # A non-archive cannot qualify as a required component.
            continue
    for component, (key, expected) in DIRECT.items():
        need(found.get(component)==key, 'Missing or misplaced key component: '+component)
        need(digest(ROOT/key)==expected, 'Review changed key component: '+component)
    need(found.get('sparkNH','').startswith('mods/'), 'Missing Forge sparkNH.')

def world():
    root = directory(ROOT/'World')
    level = local(root/'level.dat')
    need(level.stat().st_nlink==1 and level.stat().st_size>0, 'Missing existing world.')
    props = local(ROOT/'server.properties').read_text('latin-1')
    names = re.findall(r'(?m)^[ \t]*level-name[ \t]*[:=][ \t]*([^\r\n]*)', props)
    need(names==['World'], 'Check level-name before launch.')

def package():
    # Run on the assembled delivery (shared + exactly one mode).
    need(ROOT == ROOT.resolve() == Path.cwd(), 'Wrong package root.')
    for name, expected in [(CORE,REQUIRED[CORE]),(BATCH,REQUIRED[BATCH]),(ARGS,ARG_HASH),
                           ('nut-293.reviewed',REQUIRED['nut-293.reviewed']),DIRECT['NutBridge']]:
        need(digest(ROOT/name)==expected, 'Wrong package file: '+name)
    need(check_args()==(PROPOSED,7), 'Wrong profile.')
    mods = directory(ROOT/'mods')
    entries = [p for p in mods.iterdir() if p.suffix.casefold() in ('.jar','.zip')]
    need(len(entries)==1 and entries[0].name==BRIDGE_NAME, 'Package requires one approved bridge.')
    print('[Nut19] Offline delta OK. Verify external SHA256SUMS separately.')
